#!/usr/bin/env python3
"""게임 서비스 — 승리의 정당성을 검증하고 순위표 서비스 내부 API 로 점수를 올린다.

  GET  /                           클라이언트 데모 페이지
  POST /v1/users                   {user_id, name}  사용자 등록
  POST /v1/matches                 {user_id}        경기 시작 → match_id 발급
  POST /v1/matches/{match_id}/win  {user_id}        승리 보고 (검증 후 +1점)

점수는 클라이언트가 정하지 않는다. 서버가 발급한 경기만, 한 번만, 최소 경기 시간이 지나야 +1.
"""
import json, os, random, re, threading, time, urllib.request, uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import pymysql

E = os.environ
LEADERBOARD = E.get("LEADERBOARD_URL", "http://127.0.0.1:8081")
MIN_MATCH_SEC = float(E.get("MIN_MATCH_SEC", 1))
UID = re.compile(r"[\w-]{1,24}")
PAGE = open(os.path.join(os.path.dirname(os.path.abspath(__file__)), "index.html"), "rb").read()


def db():
    return pymysql.connect(host=E.get("MYSQL_HOST", "localhost"), port=int(E.get("MYSQL_PORT", 3306)),
                           user=E.get("GSB_MYSQL_USER"), password=E.get("GSB_MYSQL_PASSWORD"),
                           database=E.get("MYSQL_DB", "leaderboard"), autocommit=True,
                           cursorclass=pymysql.cursors.DictCursor)


def post_score(user_id, points):
    req = urllib.request.Request(f"{LEADERBOARD}/v1/scores", method="POST",
                                 data=json.dumps({"user_id": user_id, "points": points}).encode(),
                                 headers={"Content-Type": "application/json",
                                          "X-Internal-Token": E["GSB_INTERNAL_TOKEN"]})
    with urllib.request.urlopen(req, timeout=3) as r:
        return json.loads(r.read())


def win(match_id, user_id):
    with db() as c, c.cursor() as cur:
        # 원자적으로 '내 경기 · 미종료 · 최소 시간 경과' 를 확인하고 종료 처리 → 중복 보고·조작 차단
        n = cur.execute("UPDATE matches SET finished_at=NOW(3) WHERE match_id=%s AND user_id=%s "
                        "AND finished_at IS NULL AND started_at <= NOW(3) - INTERVAL %s SECOND",
                        (match_id, user_id, MIN_MATCH_SEC))
    if not n:
        return None
    return post_score(user_id, 1)


def start_match(user_id):
    with db() as c, c.cursor() as cur:
        if not cur.execute("SELECT 1 FROM users WHERE user_id=%s", (user_id,)):
            return None
        mid = uuid.uuid4().hex
        cur.execute("INSERT INTO matches (match_id,user_id) VALUES (%s,%s)", (mid, user_id))
    return mid


# ── 봇 시뮬레이터: 시드 사용자들이 실제 경로(경기 발급 → 검증 → 승리)로 계속 경기 ──
SIM = {"on": False, "rate": 5}


def contenders():
    """선두권(대략 1~14위) — 순위 다툼이 눈에 보이도록 봇 승리의 절반을 여기에 몰아준다."""
    top = json.loads(urllib.request.urlopen(f"{LEADERBOARD}/v1/scores", timeout=3).read())["data"]
    if not top:
        return []
    near = json.loads(urllib.request.urlopen(f"{LEADERBOARD}/v1/scores/{top[-1]['user_id']}", timeout=3).read())
    return list({r["user_id"] for r in top + near["neighbors"]})


def bot_game(user_id):
    try:
        mid = start_match(user_id)
        time.sleep(MIN_MATCH_SEC + 0.05)
        win(mid, user_id)
    except Exception as e:
        print("bot error", e, flush=True)


def sim_loop():
    users, hot, tick = [], [], 0
    while True:
        if not SIM["on"]:
            time.sleep(0.5)
            continue
        try:
            if not users or tick % 50 == 0:
                with db() as c, c.cursor() as cur:
                    cur.execute("SELECT user_id FROM users WHERE user_id LIKE 'player%%'")
                    users = [r["user_id"] for r in cur.fetchall()]
            if tick % 5 == 0:
                hot = contenders()
            tick += 1
            if users:
                u = random.choice(hot) if hot and random.random() < 0.5 else random.choice(users)
                threading.Thread(target=bot_game, args=(u,), daemon=True).start()
        except Exception as e:
            print("sim error", e, flush=True)
        time.sleep(1 / SIM["rate"])


class H(BaseHTTPRequestHandler):
    def send(self, code, body, ctype="application/json; charset=utf-8"):
        b = body if isinstance(body, bytes) else json.dumps(body, ensure_ascii=False).encode()
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(b)))
        self.end_headers()
        self.wfile.write(b)

    def do_GET(self):
        if self.path in ("/", "/index.html"):
            return self.send(200, PAGE, "text/html; charset=utf-8")
        if self.path == "/health":
            return self.send(200, {"ok": True})
        if self.path == "/v1/sim":
            return self.send(200, SIM)
        self.send(404, {"error": "not found"})

    def do_POST(self):
        if self.path == "/v1/sim":
            try:
                body = json.loads(self.rfile.read(int(self.headers.get("Content-Length", 0))) or b"{}")
                SIM["on"] = bool(body.get("on", SIM["on"]))
                SIM["rate"] = max(1, min(int(body.get("rate", SIM["rate"])), 30))
            except Exception:
                return self.send(400, {"error": "bad request"})
            return self.send(200, SIM)
        try:
            body = json.loads(self.rfile.read(int(self.headers.get("Content-Length", 0))) or b"{}")
            user_id = str(body["user_id"])
            assert UID.fullmatch(user_id)
        except Exception:
            return self.send(400, {"error": "bad request"})

        if self.path == "/v1/users":
            name = str(body.get("name") or user_id)[:64]
            with db() as c, c.cursor() as cur:
                cur.execute("INSERT INTO users (user_id,name) VALUES (%s,%s) "
                            "ON DUPLICATE KEY UPDATE name=VALUES(name)", (user_id, name))
            return self.send(200, {"user_id": user_id, "name": name})

        if self.path == "/v1/matches":
            mid = start_match(user_id)
            if not mid:
                return self.send(404, {"error": "unknown user"})
            return self.send(200, {"match_id": mid, "min_seconds": MIN_MATCH_SEC})

        m = re.fullmatch(r"/v1/matches/([0-9a-f]{32})/win", self.path)
        if m:
            r = win(m[1], user_id)
            return self.send(200, r) if r else self.send(409, {"error": "invalid or duplicate win"})
        self.send(404, {"error": "not found"})


if __name__ == "__main__":
    threading.Thread(target=sim_loop, daemon=True).start()
    ThreadingHTTPServer(("0.0.0.0", int(E.get("PORT", 8080))), H).serve_forever()
