import asyncio
import os
import random
import sqlite3
import time
from collections import OrderedDict, deque
from contextlib import asynccontextmanager
from dataclasses import dataclass
from datetime import datetime, timezone
from pathlib import Path
from typing import Annotated, Literal
from uuid import UUID

from fastapi import FastAPI, HTTPException, Request
from pydantic import BaseModel, Field


@dataclass(frozen=True)
class Settings:
    path: Path = Path("/data/ledger.sqlite3")
    starts_per_second: int = 1000
    queue_capacity: int = 10000
    delay_min: float = 2
    delay_max: float = 10
    deadline: float = 30

    def __post_init__(self):
        if self.starts_per_second < 1 or self.queue_capacity < 0:
            raise ValueError("Invalid payment admission limits")
        if not (0 <= self.delay_min <= self.delay_max < float("inf") and 0 < self.deadline < float("inf")):
            raise ValueError("Invalid payment timing limits")

    @classmethod
    def from_env(cls):
        return cls(
            path=Path(os.getenv("PAYMENT_LEDGER_PATH", "/data/ledger.sqlite3")),
            starts_per_second=int(os.getenv("PAYMENT_STARTS_PER_SECOND", "1000")),
            queue_capacity=int(os.getenv("PAYMENT_QUEUE_CAPACITY", "10000")),
            delay_min=float(os.getenv("PAYMENT_DELAY_MIN_SECONDS", "2")),
            delay_max=float(os.getenv("PAYMENT_DELAY_MAX_SECONDS", "10")),
            deadline=float(os.getenv("PAYMENT_DEADLINE_SECONDS", "30")),
        )


class PaymentRequest(BaseModel):
    paymentId: UUID
    amount: Annotated[int, Field(strict=True, gt=0, le=2**63 - 1)]


class Payment(PaymentRequest):
    status: Literal["PENDING", "APPROVED", "FAILED"]
    approvedAt: datetime | None = None


class Ledger:
    """One event loop owns the database, queue, rate window and request waiters."""

    def __init__(self, settings):
        self.settings = settings
        settings.path.parent.mkdir(parents=True, exist_ok=True)
        self.db = sqlite3.connect(settings.path)
        self.db.row_factory = sqlite3.Row
        self.db.executescript("""
            PRAGMA journal_mode=WAL;
            CREATE TABLE IF NOT EXISTS payments (
                id TEXT PRIMARY KEY, amount INTEGER NOT NULL, deadline REAL NOT NULL,
                status TEXT NOT NULL, started REAL, ready REAL, approved REAL
            );
            CREATE INDEX IF NOT EXISTS payment_starts ON payments(started) WHERE started IS NOT NULL;
            CREATE INDEX IF NOT EXISTS payment_due ON payments(ready) WHERE status = 'PENDING';
            CREATE INDEX IF NOT EXISTS payment_deadlines ON payments(deadline) WHERE status = 'PENDING';
        """)
        now = time.time()
        self.starts = deque(row[0] for row in self.db.execute(
            "SELECT started FROM payments WHERE started > ? ORDER BY started", (now - 1,)
        ))
        self.waiting = OrderedDict.fromkeys(row[0] for row in self.db.execute(
            "SELECT id FROM payments WHERE status='PENDING' AND started IS NULL ORDER BY rowid"
        ))
        self.events = {row[0]: asyncio.Event() for row in self.db.execute(
            "SELECT id FROM payments WHERE status='PENDING'"
        )}
        self.advance()

    def row(self, key):
        return self.db.execute("SELECT * FROM payments WHERE id=?", (key,)).fetchone()

    def trim_starts(self, now):
        while self.starts and self.starts[0] <= now - 1:
            self.starts.popleft()

    def start(self, key, now):
        self.starts.append(now)
        delay = random.uniform(self.settings.delay_min, self.settings.delay_max)
        self.db.execute("UPDATE payments SET started=?, ready=? WHERE id=?", (now, now + delay, key))

    def register(self, key, amount, arrival):
        row = self.row(key)
        if row:
            if row["amount"] != amount:
                raise HTTPException(409, "The payment ID already has a different amount")
            return
        now = time.time()
        self.trim_starts(now)
        immediate = not self.waiting and len(self.starts) < self.settings.starts_per_second
        deadline = arrival + self.settings.deadline
        expired = now >= deadline
        if not expired and not immediate and len(self.waiting) >= self.settings.queue_capacity:
            raise HTTPException(429, "Payment queue is full", headers={"Retry-After": "1"})
        with self.db:
            self.db.execute("INSERT INTO payments(id, amount, deadline, status) VALUES (?, ?, ?, ?)",
                            (key, amount, deadline, "FAILED" if expired else "PENDING"))
            if expired:
                return
            if immediate:
                self.start(key, now)
            else:
                self.waiting[key] = None
            self.events[key] = asyncio.Event()

    def advance(self):
        now = time.time()
        self.trim_starts(now)
        with self.db:
            expired = self.db.execute(
                "UPDATE payments SET status='FAILED' WHERE status='PENDING' AND deadline<=? RETURNING id", (now,)
            ).fetchall()
            for row in expired:
                self.waiting.pop(row[0], None)
            now = time.time()
            approved = self.db.execute("""
                UPDATE payments SET status='APPROVED', approved=?
                WHERE status='PENDING' AND ready<=? AND deadline>? RETURNING id
            """, (now, now, now)).fetchall()
            while self.waiting and len(self.starts) < self.settings.starts_per_second:
                key, _ = self.waiting.popitem(last=False)
                self.start(key, time.time())
        for row in expired + approved:
            self.events.pop(row[0]).set()

    async def run(self):
        while True:
            if self.events:
                self.advance()
            await asyncio.sleep(.01)

    def read(self, key):
        row = self.row(key)
        if row is None:
            raise HTTPException(404, "Unknown payment ID")
        if row["status"] == "PENDING" and row["deadline"] <= time.time():
            self.advance()
            row = self.row(key)
        return row

    async def charge(self, key, amount, arrival):
        self.register(key, amount, arrival)
        row = self.read(key)
        if row["status"] == "PENDING":
            try:
                await asyncio.wait_for(self.events[key].wait(), max(0, row["deadline"] - time.time()))
            except TimeoutError:
                self.advance()
            row = self.read(key)
        if row["status"] == "FAILED":
            raise HTTPException(504, "Payment deadline expired")
        return row


def payment_result(row):
    stamp = row["approved"]
    return Payment(paymentId=row["id"], amount=row["amount"], status=row["status"],
                   approvedAt=datetime.fromtimestamp(stamp, timezone.utc) if stamp is not None else None)


class PaymentArrival:
    def __init__(self, app):
        self.app = app

    async def __call__(self, scope, receive, send):
        if scope["type"] != "http" or scope["method"] != "POST" or scope["path"] != "/payments":
            await self.app(scope, receive, send)
            return
        arrival = time.time()
        scope.setdefault("state", {})["arrival"] = arrival
        deadline = arrival + scope["app"].state.ledger.settings.deadline

        async def receive_before_deadline():
            try:
                async with asyncio.timeout(max(0, deadline - time.time())):
                    return await receive()
            except TimeoutError:
                raise HTTPException(504, "Payment deadline expired while reading the body") from None

        await self.app(scope, receive_before_deadline, send)


def create_app(settings=None):
    @asynccontextmanager
    async def lifespan(app):
        ledger = Ledger(settings or Settings.from_env())
        app.state.ledger = ledger
        worker = asyncio.create_task(ledger.run())
        try:
            yield
        finally:
            worker.cancel()
            try:
                await worker
            except asyncio.CancelledError:
                pass
            ledger.db.close()

    app = FastAPI(title="Traffic Challenge Payment", version="1.0", lifespan=lifespan)
    app.add_middleware(PaymentArrival)

    @app.get("/health")
    async def health():
        return {"status": "ok"}

    @app.post("/payments", response_model=Payment, response_model_exclude_none=True, responses={
        409: {"description": "Same payment ID with a different amount"},
        429: {"description": "Waiting queue is full"},
        504: {"description": "Payment deadline expired"},
    })
    async def charge(body: PaymentRequest, request: Request):
        row = await request.app.state.ledger.charge(str(body.paymentId), body.amount, request.state.arrival)
        return payment_result(row)

    @app.get("/payments/{paymentId}", response_model=Payment, response_model_exclude_none=True,
             responses={404: {"description": "Unknown payment ID"}})
    async def lookup(paymentId: UUID, request: Request):
        return payment_result(request.app.state.ledger.read(str(paymentId)))

    return app


app = create_app()
