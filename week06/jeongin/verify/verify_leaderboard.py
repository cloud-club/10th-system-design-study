"""실시간 게임 순위표 설계 검증 (로컬 Redis 7, SQLite로 Aurora의 SQL 정렬을 흉내 낸다).

1) 메모리와 지연: 사용자 250만 명을 넣고 1명당 메모리와 명령 지연을 잰다.
2) 점수 반영: 경기 결과가 중복·순서 뒤바뀜으로 도착해도 DB와 Redis의 최종 값이 같은지,
   reached_at을 GREATEST로 갱신해야 하는 이유, ZINCRBY와의 차이를 확인한다.
3) 동점: 같은 점수·같은 ms 동점이 많을 때 Redis 순서와 SQL 최종 순위가 같은지 확인한다.
4) 보정: DB 커밋 직후 서버가 죽어 Redis 반영이 빠져도 DB 기반 스위퍼가 메우는지,
   Redis에 DB보다 큰 잘못된 값이 들어가면 GT로는 못 고치고 재구축으로 고쳐지는지 확인한다.
5) 샤딩: 동점이 섞인 상태에서 해시 샤드 16개의 분산 조회가 단일 정렬 집합과 같은지 확인한다.

실행: redis-server --port 6390 --save '' --daemonize yes; python3 verify_leaderboard.py
"""
import random
import sqlite3
import time

import redis

r = redis.Redis(port=6390, decode_responses=True)
r.flushall()
random.seed(10)

TBITS = 32                       # 한 달은 최대 2,678,400,000ms < 2^32
PMAX = (1 << 21) - 1             # 53비트 중 남는 21비트 → 점수 상한 2,097,151
TMAX = (1 << TBITS) - 1


def composite(points, ms_in_month):
    """점수가 같으면 먼저 도달한(ms가 작은) 쪽이 더 큰 값. 2^53 이하라 double로 정확히 표현된다."""
    assert 0 <= points <= PMAX and 0 <= ms_in_month <= TMAX
    return points * (1 << TBITS) + (TMAX - ms_in_month)


def uid(n):
    return f'{n:010d}'           # 고정 폭: 사전순 = 숫자순


# ---------- 1) 메모리와 지연 ----------
N = 2_500_000
base = r.info('memory')['used_memory']
p = r.pipeline(transaction=False)
for i in range(N):
    p.zadd('lb:mem', {uid(i): composite(random.randint(0, 30_000), random.randint(0, 2_600_000_000))})
    if i % 10_000 == 9_999:
        p.execute()
p.execute()
used = r.info('memory')['used_memory'] - base
print(f'[메모리] {N:,}명 {used / 2**20:.0f}MiB, 1명당 {used / N:.0f}B '
      f'→ 2,500만 명 선형 환산 약 {used / N * 25_000_000 / 2**30:.1f}GiB')


def lat(fn, n=5000):
    ts = []
    for _ in range(n):
        a = time.perf_counter(); fn(); ts.append(time.perf_counter() - a)
    ts.sort()
    return ts[len(ts) // 2] * 1e3, ts[int(len(ts) * .99)] * 1e3


ids = iter([uid(random.randrange(N)) for _ in range(15000)])
print('[지연] ZREVRANGE 0 9   P50 %.3fms P99 %.3fms' % lat(lambda: r.zrevrange('lb:mem', 0, 9, withscores=True)))
print('[지연] ZREVRANK        P50 %.3fms P99 %.3fms' % lat(lambda: r.zrevrank('lb:mem', next(ids))))
print('[지연] ZADD GT         P50 %.3fms P99 %.3fms' % lat(lambda: r.zadd('lb:mem', {next(ids): composite(30_001, 1)}, gt=True)))
r.delete('lb:mem')

# ---------- 2) 점수 반영 ----------
U = 20_000
results = []                     # (match_id, user, ended_at_ms, gain)
for m in range(150_000):
    ended = random.randint(0, 2_600_000_000)
    for u in random.sample(range(U), 2):          # 1:1 경기: 결과 행 2개
        results.append((m, uid(u), ended, random.choice([0, 10, 20, 30])))
truth = {}                                         # 정답: 경기 종료 시각 순으로 쌓은 값
for m, u, t, g in sorted(results, key=lambda x: x[2]):
    if g:
        pts, rt = truth.get(u, (0, 0)); truth[u] = (pts + g, t)

# 도착 순서: 대부분 종료 순서대로지만 재시도로 늦게 오는 결과와 재전송(5%)이 섞인다
arrivals = [(t + (random.expovariate(1 / 2_000) if random.random() < 0.97 else random.uniform(0, 600_000)), x)
            for x in results for t in [x[2]]]
arrivals += [(a + random.uniform(0, 60_000), x) for a, x in random.sample(arrivals, len(arrivals) // 20)]
arrivals.sort(key=lambda z: z[0])


def apply(policy):
    """DB 반영을 흉내 낸다. 커밋마다 Redis에 ZADD GT를 보낸다."""
    key = f'lb:{policy}'
    seen, db, incr = set(), {}, {}
    p = r.pipeline(transaction=False)
    for _, (m, u, t, g) in arrivals:
        if (m, u) in seen:                          # UNIQUE(match_id, user_id)
            continue
        seen.add((m, u))
        if g == 0:
            continue
        pts, rt = db.get(u, (0, 0))
        rt = max(rt, t) if policy == 'greatest' else t
        db[u] = (pts + g, rt)
        p.zadd(key, {u: composite(*db[u])}, gt=True)
    p.execute()
    return key, db


k1, db1 = apply('greatest')
k2, db2 = apply('overwrite')
bad_redis = sum(1 for u, v in db1.items() if int(r.zscore(k1, u)) != composite(*v))
bad_rt1 = sum(1 for u in truth if db1[u] != truth[u])
bad_rt2 = sum(1 for u in truth if db2[u] != truth[u])
p = r.pipeline(transaction=False)
for _, (m, u, t, g) in arrivals:
    if g: p.zincrby('lb:incr', g, u)
p.execute()
bad_incr = sum(1 for u, (pts, _) in truth.items() if int(r.zscore('lb:incr', u)) != pts)
late = sum(1 for i in range(1, len(arrivals)) if arrivals[i][1][2] < arrivals[i - 1][1][2])
print(f'[반영] 결과 {len(arrivals):,}건(재전송 포함, 종료 순서와 다른 도착 {late:,}건)')
print(f'       reached_at=GREATEST: 정답과 다른 사용자 {bad_rt1}명 · Redis가 DB와 다른 사용자 {bad_redis}명')
print(f'       reached_at=종료 시각 덮어쓰기: 정답과 다른 사용자 {bad_rt2:,}명')
print(f'       같은 결과를 ZINCRBY로 더하면: 점수가 틀린 사용자 {bad_incr:,}명')

# ---------- 3) 동점과 SQL 최종 순위 ----------
db = sqlite3.connect(':memory:')
db.execute('create table monthly_scores(user_id text primary key, points int, reached_ms int)')
rows = [(uid(i), random.randint(0, 50) * 10, random.randint(0, 200) * 1000) for i in range(200_000)]  # 동점 다수
db.executemany('insert into monthly_scores values (?,?,?)', rows)
p = r.pipeline(transaction=False)
for u, pts, t in rows:
    p.zadd('lb:tie', {u: composite(pts, t)})
p.execute()
sql = [u for (u,) in db.execute('select user_id from monthly_scores order by points desc, reached_ms asc, user_id desc')]
red = r.zrevrange('lb:tie', 0, -1)
ties = len(rows) - len({composite(p_, t) for _, p_, t in rows})
print(f'[동점] 20만 명 중 합성 점수가 겹치는 사용자 {ties:,}명 → Redis 순서와 SQL(points DESC, reached_ms ASC, user_id DESC) 순서 일치: {sql == red}')

# ---------- 4) 보정 ----------
truth4 = {u: (random.randint(1, 500) * 10, random.randint(0, 2_600_000_000)) for u in map(uid, range(50_000))}
lost = set(random.sample(list(truth4), 500))        # 커밋 직후 서버가 죽어 Redis 반영이 빠진 사용자
p = r.pipeline(transaction=False)
for u, v in truth4.items():
    if u not in lost:
        p.zadd('lb:sw', {u: composite(*v)}, gt=True)
p.execute()
before = sum(1 for u, v in truth4.items() if r.zscore('lb:sw', u) != composite(*v))
p = r.pipeline(transaction=False)                   # 스위퍼: updated_at이 최근인 행을 다시 반영
for u, v in truth4.items():
    p.zadd('lb:sw', {u: composite(*v)}, gt=True)
p.execute()
after = sum(1 for u, v in truth4.items() if r.zscore('lb:sw', u) != composite(*v))
print(f'[보정] 커밋 후 Redis 반영이 빠진 사용자 {before}명 → DB 스위퍼 한 번 후 {after}명')

wrong = random.sample(list(truth4), 100)            # 버그로 DB보다 큰 값이 들어간 경우
for u in wrong:
    r.zadd('lb:sw', {u: composite(truth4[u][0] + 1000, 0)})
p = r.pipeline(transaction=False)
for u, v in truth4.items():
    p.zadd('lb:sw', {u: composite(*v)}, gt=True)
p.execute()
gt_fix = sum(1 for u in wrong if r.zscore('lb:sw', u) != composite(*truth4[u]))
p = r.pipeline(transaction=False)                   # 정확 재구축: 임시 키에 DB 값을 넣고 RENAME
for u, v in truth4.items():
    p.zadd('lb:sw:rebuild', {u: composite(*v)})
p.rename('lb:sw:rebuild', 'lb:sw')
p.execute()
rb_fix = sum(1 for u, v in truth4.items() if r.zscore('lb:sw', u) != composite(*v))
print(f'[복구] DB보다 큰 잘못된 값 100명 → GT 스위퍼 후에도 {gt_fix}명 틀림 → 임시 키 재구축·RENAME 후 {rb_fix}명')

# ---------- 5) 샤딩 (동점 포함) ----------
S = 16
users = {uid(i): composite(random.randint(0, 200) * 10, random.randint(0, 100) * 1000) for i in range(200_000)}
p = r.pipeline(transaction=False)
for u, c in users.items():
    p.zadd('lb:one', {u: c})
    p.zadd(f'lb:s{int(u) % S}', {u: c})
p.execute()


def order_key(member, score):
    return (score, member)                          # ZREVRANGE 순서: 점수 내림차순, 같으면 멤버 역사전순


def top10_sharded():
    cands = [x for s in range(S) for x in r.zrevrange(f'lb:s{s}', 0, 9, withscores=True)]
    return [u for u, sc in sorted(cands, key=lambda x: order_key(*x), reverse=True)[:10]]


def rank_sharded(u):
    c = users[u]
    higher = sum(r.zcount(f'lb:s{s}', f'({c}', '+inf') for s in range(S))
    same = sum(1 for s in range(S) for m in r.zrangebyscore(f'lb:s{s}', c, c) if m > u)
    return higher + same


def neighbors_sharded(u, k=4):
    c = users[u]; cands = []
    for s in range(S):
        key = f'lb:s{s}'
        cands += r.zrangebyscore(key, c, c, withscores=True)
        cands += r.zrangebyscore(key, f'({c}', '+inf', start=0, num=k, withscores=True)
        cands += r.zrevrangebyscore(key, f'({c}', '-inf', start=0, num=k, withscores=True)
    ordered = [m for m, sc in sorted(set(cands), key=lambda x: order_key(*x), reverse=True)]
    i = ordered.index(u)
    return ordered[max(i - k, 0): i + k + 1]


sample = random.sample(list(users), 1000)
ok_top = top10_sharded() == r.zrevrange('lb:one', 0, 9)
ok_rank = all(rank_sharded(u) == r.zrevrank('lb:one', u) for u in sample)
ok_nb = all(neighbors_sharded(u) == r.zrevrange('lb:one', max(r.zrevrank('lb:one', u) - 4, 0), r.zrevrank('lb:one', u) + 4)
            for u in sample)
tie_users = len(users) - len(set(users.values()))
print(f'[샤딩 16개] 동점 사용자 {tie_users:,}명 포함 · 상위 10 일치 {ok_top} · 1,000명 순위 일치 {ok_rank} · 앞뒤 4명 일치 {ok_nb}')
