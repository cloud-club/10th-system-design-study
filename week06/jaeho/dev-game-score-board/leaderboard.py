#!/usr/bin/env python3
"""순위표 서비스 — 레디스 고정 파티션(점수 구간 샤딩) + MySQL.

  POST /v1/scores            내부 API (게임 서비스만, X-Internal-Token)  {user_id, points}
  GET  /v1/scores            상위 10명
  GET  /v1/scores/{user_id}  내 순위 + 앞뒤 4명

CLI:  leaderboard.py serve | rebuild <YYYYMM> | archive <YYYYMM> | seed <N> | selftest
"""
import json, os, random, re, sys, time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import pymysql, redis

E = os.environ
SHARD_SIZE = int(E.get("SHARD_SIZE", 100))   # [1,100] [101,200] ... 마지막 샤드는 위로 열린 구간
NUM_SHARDS = int(E.get("NUM_SHARDS", 10))
# 샤드 i 는 REDIS_SHARD_URLS[i % len] 에 둔다. 실습은 레디스 1대에 키 10개, 운영은 URL 을 늘리면 된다
SHARDS = [redis.Redis.from_url(u, decode_responses=True)
          for u in E.get("REDIS_SHARD_URLS", "redis://localhost:6379/0").split(",")]
CACHE = redis.Redis.from_url(E.get("REDIS_CACHE_URL", "redis://localhost:6379/1"), decode_responses=True)
TOKEN = E.get("GSB_INTERNAL_TOKEN", "")
PROFILE_TTL = 600


def db():
    # ponytail: 요청마다 연결. 부하가 커지면 커넥션 풀(DBUtils 등)로
    return pymysql.connect(host=E.get("MYSQL_HOST", "localhost"), port=int(E.get("MYSQL_PORT", 3306)),
                           user=E.get("GSB_MYSQL_USER"), password=E.get("GSB_MYSQL_PASSWORD"),
                           database=E.get("MYSQL_DB", "leaderboard"), autocommit=True,
                           cursorclass=pymysql.cursors.DictCursor)


def this_month():
    return time.strftime("%Y%m")


# ── 고정 파티션 ────────────────────────────────────────────────
def shard_of(score):
    return max(0, min((score - 1) // SHARD_SIZE, NUM_SHARDS - 1))

def zkey(month, i): return f"lb:{month}:s{i}"
def rconn(i): return SHARDS[i % len(SHARDS)]
def pos_key(month): return f"pos:{month}"           # 샤드 위치 캐시: user_id → 점수
def lastwin_key(month): return f"lastwin:{month}"   # 사용자 해시: user_id → 마지막 승리 시각(ms)


def apply_points(month, user_id, points, won_ms):
    """레디스 반영만. MySQL 기록은 호출자가 먼저 한다 (복구의 원본)."""
    new = CACHE.hincrby(pos_key(month), user_id, points)
    CACHE.hset(lastwin_key(month), user_id, won_ms)
    s_new, s_old = shard_of(new), shard_of(new - points)
    rconn(s_new).zadd(zkey(month, s_new), {user_id: new}, gt=True)   # 점수는 늘기만 하므로 GT 로 역행 방지
    if new - points > 0 and s_old != s_new:
        rconn(s_old).zrem(zkey(month, s_old), user_id)               # 구간이 바뀌면 옛 샤드에서 제거
    # 동시 갱신 경합: 그 사이 다른 갱신이 점수를 더 올려 샤드가 바뀌었다면 내가 넣은 원소를 치운다
    cur = int(CACHE.hget(pos_key(month), user_id))
    if shard_of(cur) != s_new:
        rconn(s_new).zrem(zkey(month, s_new), user_id)
    return new


def update_score(user_id, points):
    month, now = this_month(), time.time()
    with db() as c, c.cursor() as cur:
        cur.execute("INSERT INTO wins (month,user_id,points,won_at) VALUES (%s,%s,%s,FROM_UNIXTIME(%s))",
                    (month, user_id, points, now))
    new = apply_points(month, user_id, points, int(now * 1000))
    # 화면용 최근 이벤트 50건 (실시간 피드)
    ev = {"t": int(now * 1000), "user_id": user_id, "points": points, "score": new,
          "from": shard_of(new - points) if new > points else None, "to": shard_of(new)}
    CACHE.lpush(f"events:{month}", json.dumps(ev))
    CACHE.ltrim(f"events:{month}", 0, 49)
    return new


def live(month=None):
    """화면 1초 폴링용: 상위 10명 + 샤드별 인원 + 최근 이벤트."""
    month = month or this_month()
    shards = [{"shard": i, "lo": i * SHARD_SIZE + 1, "hi": (i + 1) * SHARD_SIZE if i < NUM_SHARDS - 1 else None,
               "count": rconn(i).zcard(zkey(month, i))} for i in range(NUM_SHARDS)]
    events = [json.loads(e) for e in CACHE.lrange(f"events:{month}", 0, 49)]
    names = profiles(list({e["user_id"] for e in events})) if events else {}
    for e in events:
        e["user_name"] = names.get(e["user_id"]) or e["user_id"]
    return {"top": top10(month), "total": sum(s["count"] for s in shards), "shards": shards, "events": events}


def count_greater(month, score):
    """나보다 점수가 높은 사람 수 = 위쪽 샤드 인원 합(ZCARD, O(1)) + 내 샤드 안의 ZCOUNT."""
    s = shard_of(score)
    above = sum(rconn(i).zcard(zkey(month, i)) for i in range(s + 1, NUM_SHARDS))
    return above + rconn(s).zcount(zkey(month, s), f"({score}", "+inf")


def range_by_position(month, start, stop):
    """전역 0-기반 위치 [start, stop] 의 (user_id, score). 최고 구간 샤드부터 내려가며 자른다."""
    out, offset = [], 0
    for i in reversed(range(NUM_SHARDS)):
        if stop < offset:
            break
        n = rconn(i).zcard(zkey(month, i))
        if n and start < offset + n:
            lo, hi = max(start - offset, 0), min(stop - offset, n - 1)
            out += [(u, int(s)) for u, s in rconn(i).zrevrange(zkey(month, i), lo, hi, withscores=True)]
        offset += n
    return out


def decorate(month, rows):
    """순위(동점=같은 순위) + 이름. 같은 점수끼리는 마지막 승리 시각이 이른 쪽이 위."""
    if not rows:
        return []
    ts = dict(zip([u for u, _ in rows], CACHE.hmget(lastwin_key(month), [u for u, _ in rows])))
    # ponytail: 동점 정렬은 가져온 페이지 안에서만. 페이지 경계에 걸친 동점 묶음까지 맞추려면 ZSET 점수에 시각을 섞어야 함
    rows.sort(key=lambda r: (-r[1], int(ts[r[0]] or 0)))
    rank = {s: count_greater(month, s) + 1 for s in {s for _, s in rows}}
    names = profiles([u for u, _ in rows])
    return [{"user_id": u, "user_name": names.get(u) or u, "rank": rank[s], "score": s} for u, s in rows]


def profiles(user_ids):
    """프로필 캐시(레디스 해시) → 없으면 MySQL 에서 채운다."""
    pipe = CACHE.pipeline()
    for u in user_ids:
        pipe.hget(f"profile:{u}", "name")
    got = dict(zip(user_ids, pipe.execute()))
    miss = [u for u, n in got.items() if n is None]
    if miss:
        with db() as c, c.cursor() as cur:
            cur.execute("SELECT user_id,name FROM users WHERE user_id IN (%s)" % ",".join(["%s"] * len(miss)), miss)
            for r in cur.fetchall():
                got[r["user_id"]] = r["name"]
                CACHE.hset(f"profile:{r['user_id']}", "name", r["name"])
                CACHE.expire(f"profile:{r['user_id']}", PROFILE_TTL)
    return got


def top10(month=None):
    month = month or this_month()
    return decorate(month, range_by_position(month, 0, 9))


def player(user_id, month=None):
    month = month or this_month()
    score = CACHE.hget(pos_key(month), user_id)
    if score is None:
        return None
    score, s = int(score), shard_of(int(score))
    pos = sum(rconn(i).zcard(zkey(month, i)) for i in range(s + 1, NUM_SHARDS)) \
        + rconn(s).zrevrank(zkey(month, s), user_id)
    return {"user_id": user_id, "score": score, "rank": count_greater(month, score) + 1,
            "neighbors": decorate(month, range_by_position(month, max(pos - 4, 0), pos + 4))}


def total(month=None):
    month = month or this_month()
    return sum(rconn(i).zcard(zkey(month, i)) for i in range(NUM_SHARDS))


def clear(month):
    for i in range(NUM_SHARDS):
        rconn(i).delete(zkey(month, i))
    CACHE.delete(pos_key(month), lastwin_key(month))


# ── 운영 작업 ──────────────────────────────────────────────────
def rebuild(month):
    """장애 복구: MySQL 승리 기록을 처음부터 재생해 정렬 집합을 다시 만든다."""
    clear(month)
    n = 0
    with db() as c, c.cursor(pymysql.cursors.SSDictCursor) as cur:
        cur.execute("SELECT user_id,points,UNIX_TIMESTAMP(won_at) t FROM wins WHERE month=%s ORDER BY id", (month,))
        for r in cur:
            apply_points(month, r["user_id"], r["points"], int(float(r["t"]) * 1000))
            n += 1
    return n


def archive(month):
    """지난달 순위표를 이력 저장소(MySQL)로 옮기고 레디스에서 지운다."""
    rows, rank, prev = range_by_position(month, 0, 10**9), 0, None
    with db() as c, c.cursor() as cur:
        for pos, (u, s) in enumerate(rows):
            rank = rank if s == prev else pos + 1
            prev = s
            cur.execute("REPLACE INTO leaderboard_history VALUES (%s,%s,%s,%s)", (month, u, s, rank))
    clear(month)
    return len(rows)


def seed(n):
    """데모용: 사용자 n명 생성 + 무작위 승리. 점수가 여러 샤드에 퍼지게 한다."""
    with db() as c, c.cursor() as cur:
        for i in range(n):
            u = f"player{i:04d}"
            cur.execute("INSERT IGNORE INTO users (user_id,name) VALUES (%s,%s)", (u, f"플레이어 {i}"))
            update_score(u, random.randint(1, SHARD_SIZE * NUM_SHARDS))


def selftest():
    """임시 월 키로 무작위 갱신 후 무차별 계산과 비교."""
    month = f"test{random.randint(0, 10**6)}"
    truth = {}
    try:
        for _ in range(2000):
            u, p = f"u{random.randint(0, 300)}", random.choice([1, 1, 1, 7, 60, 150])
            truth[u] = truth.get(u, 0) + p
            apply_points(month, u, p, int(time.time() * 1000))
        order = sorted(truth.items(), key=lambda kv: -kv[1])
        assert total(month) == len(truth)
        for i in range(NUM_SHARDS):   # 모든 원소가 자기 점수 구간 샤드에만 있다
            for u, s in rconn(i).zrange(zkey(month, i), 0, -1, withscores=True):
                assert shard_of(int(s)) == i and truth[u] == int(s), (i, u, s)
        got = range_by_position(month, 0, 9)
        assert [s for _, s in got] == [s for _, s in order[:10]]
        for u, s in random.sample(order, 30):
            assert count_greater(month, s) + 1 == 1 + sum(1 for _, t in order if t > s)
        print(f"selftest ok: {len(truth)} users, shards={[rconn(i).zcard(zkey(month, i)) for i in range(NUM_SHARDS)]}")
    finally:
        clear(month)


# ── HTTP ──────────────────────────────────────────────────────
class H(BaseHTTPRequestHandler):
    def send(self, code, body):
        b = json.dumps(body, ensure_ascii=False).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Access-Control-Allow-Origin", "*")   # 클라이언트가 직접 조회
        self.send_header("Content-Length", str(len(b)))
        self.end_headers()
        self.wfile.write(b)

    def do_GET(self):
        if self.path == "/v1/scores":
            return self.send(200, {"data": top10(), "total": total()})
        m = re.fullmatch(r"/v1/scores/([\w-]{1,24})", self.path)
        if m:
            p = player(m[1])
            return self.send(200, p) if p else self.send(404, {"error": "not ranked"})
        if self.path == "/v1/live":
            return self.send(200, live())
        if self.path == "/health":
            return self.send(200, {"ok": True})
        self.send(404, {"error": "not found"})

    def do_POST(self):
        if self.path != "/v1/scores":
            return self.send(404, {"error": "not found"})
        if not TOKEN or self.headers.get("X-Internal-Token") != TOKEN:   # 게임 서버만 호출 가능
            return self.send(403, {"error": "internal only"})
        try:
            body = json.loads(self.rfile.read(int(self.headers.get("Content-Length", 0))))
            user_id, points = str(body["user_id"]), int(body["points"])
            assert re.fullmatch(r"[\w-]{1,24}", user_id) and 0 < points <= 1000
        except Exception:
            return self.send(400, {"error": "bad request"})
        self.send(200, {"user_id": user_id, "score": update_score(user_id, points)})


if __name__ == "__main__":
    cmd, *args = sys.argv[1:] or ["serve"]
    if cmd == "serve":
        ThreadingHTTPServer(("0.0.0.0", int(E.get("PORT", 8081))), H).serve_forever()
    elif cmd == "rebuild":
        print("replayed", rebuild(args[0]), "wins")
    elif cmd == "archive":
        print("archived", archive(args[0]), "users")
    elif cmd == "seed":
        seed(int(args[0]))
    elif cmd == "selftest":
        selftest()
