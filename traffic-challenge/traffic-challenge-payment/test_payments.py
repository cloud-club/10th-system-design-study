import asyncio
import tempfile
import time
import unittest
from contextlib import asynccontextmanager
from pathlib import Path
from uuid import uuid4

import httpx

from main import Settings, create_app


class PaymentsTest(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.path = Path(directory.name) / "ledger.sqlite3"

    @asynccontextmanager
    async def server(self, *, delay=.06, deadline=3, starts=1000, queue=2):
        app = create_app(Settings(self.path, starts, queue, delay, delay, deadline))
        async with app.router.lifespan_context(app):
            async with httpx.AsyncClient(transport=httpx.ASGITransport(app), base_url="http://test") as client:
                yield client

    def payment(self):
        return {"paymentId": str(uuid4()), "amount": 900}

    async def pending(self, client, payment):
        for _ in range(50):
            response = await client.get("/payments/" + payment["paymentId"])
            if response.status_code == 200:
                self.assertEqual(response.json()["status"], "PENDING")
                return
            await asyncio.sleep(.002)
        self.fail("payment was never registered")

    async def test_competing_posts_share_approval_and_survive_restart(self):
        payment = self.payment()
        async with self.server() as client:
            calls = [asyncio.create_task(client.post("/payments", json=payment)) for _ in range(6)]
            await self.pending(client, payment)
            mismatch = await client.post("/payments", json={**payment, "amount": 100})
            self.assertEqual(mismatch.status_code, 409)
            responses = await asyncio.gather(*calls)
            result = responses[0].json()
            self.assertEqual(result["status"], "APPROVED")
            self.assertTrue(result["approvedAt"])
            self.assertTrue(all(r.json() == result for r in responses))
        async with self.server() as client:
            self.assertEqual((await client.post("/payments", json=payment)).json(), result)

    async def test_cancelled_post_remains_pending_until_recovered(self):
        payment = self.payment()
        async with self.server(delay=.15) as client:
            task = asyncio.create_task(client.post("/payments", json=payment))
            await self.pending(client, payment)
            task.cancel()
            with self.assertRaises(asyncio.CancelledError):
                await task
        async with self.server() as client:
            self.assertEqual((await client.post("/payments", json=payment)).json()["status"], "APPROVED")

    async def test_queue_capacity_and_rolling_start_rate(self):
        first, second, third = [self.payment() for _ in range(3)]
        async with self.server(starts=1, queue=1) as client:
            started = time.monotonic()
            await client.post("/payments", json=first)
            queued = asyncio.create_task(client.post("/payments", json=second))
            await self.pending(client, second)
            self.assertEqual((await client.post("/payments", json=third)).status_code, 429)
            self.assertEqual((await client.get("/payments/" + third["paymentId"])).status_code, 404)
            self.assertEqual((await queued).json()["status"], "APPROVED")
            self.assertGreaterEqual(time.monotonic() - started, 1)

    async def test_queue_wait_and_processing_share_deadline(self):
        first, second = self.payment(), self.payment()
        async with self.server(starts=1, delay=.1, deadline=.2) as client:
            await client.post("/payments", json=first)
            self.assertEqual((await client.post("/payments", json=second)).status_code, 504)
            self.assertEqual((await client.post("/payments", json=second)).status_code, 504)
        async with self.server() as client:
            self.assertEqual((await client.get("/payments/" + second["paymentId"])).json()["status"], "FAILED")

    async def test_due_but_expired_during_outage_never_approves(self):
        payment = self.payment()
        async with self.server(delay=.08, deadline=.15) as client:
            task = asyncio.create_task(client.post("/payments", json=payment))
            await self.pending(client, payment)
            task.cancel()
            with self.assertRaises(asyncio.CancelledError):
                await task
        await asyncio.sleep(.16)
        async with self.server() as client:
            self.assertEqual((await client.post("/payments", json=payment)).status_code, 504)
            result = (await client.get("/payments/" + payment["paymentId"])).json()
            self.assertEqual(result["status"], "FAILED")
            self.assertIsNone(result.get("approvedAt"))

    async def test_health_docs_and_amount_validation(self):
        async with self.server() as client:
            for path in ["/health", "/docs", "/openapi.json"]:
                self.assertEqual((await client.get(path)).status_code, 200)
            for amount in [0, -5, 1.5, True, "100", 2**63]:
                self.assertEqual((await client.post("/payments", json={**self.payment(), "amount": amount})).status_code, 422)

    async def test_slow_request_body_consumes_payment_deadline(self):
        async def slow_upload():
            yield b'{"amount":'
            await asyncio.sleep(2)
            yield b"100}"

        async with self.server(deadline=.05) as client:
            response = await asyncio.wait_for(
                client.post("/payments", content=slow_upload(), headers={"Content-Type": "application/json"}), .5
            )
            self.assertEqual(response.status_code, 504)

    async def test_started_payment_cannot_approve_after_deadline(self):
        payment = self.payment()
        async with self.server(delay=.15, deadline=.05) as client:
            self.assertEqual((await client.post("/payments", json=payment)).status_code, 504)
            await asyncio.sleep(.16)
            state = (await client.get("/payments/" + payment["paymentId"])).json()
            self.assertEqual(state["status"], "FAILED")
            self.assertIsNone(state.get("approvedAt"))

    async def test_restart_preserves_start_rate_window(self):
        async with self.server(starts=1) as client:
            started = time.monotonic()
            await client.post("/payments", json=self.payment())
        async with self.server(starts=1) as client:
            self.assertEqual((await client.post("/payments", json=self.payment())).status_code, 200)
            self.assertGreaterEqual(time.monotonic() - started, 1)
