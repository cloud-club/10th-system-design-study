# dev-game-score-board

『가상 면접 사례로 배우는 대규모 시스템 설계 기초 2』 10장 **실시간 게임 순위표** 최종 아키텍처
(레디스 고정 파티션 + MySQL)를 NAVER Cloud에 구현한 것.

## 구성 (NCP, main-vpc 10.0.0.0/16)

| 설계 요소 | NCP 리소스 | 비고 |
|---|---|---|
| 게임 서비스 · 순위표 서비스 | Server `gsb-app` (s2-g3a, Ubuntu 24.04, public-main) | `:8080` 게임 · `:8081` 순위표, systemd |
| 레디스 순위표 (고정 파티션) | Cloud DB for Redis `gsb-redis` (Standalone 1.5GB, private-subnet-kr2) | db0: 샤드 키 `lb:{YYYYMM}:s0..s9` |
| 레디스 캐시 (샤드 위치·프로필·사용자 해시) | 같은 Redis, db1 | `pos:` `profile:` `lastwin:` |
| MySQL (사용자·점수·이력) | Cloud DB for MySQL `gsb-mysql` (8.4, Standalone, private-subnet-kr2) | DB `leaderboard` |
| 이력 저장소 | MySQL `leaderboard_history` + cron 매달 1일 | |

접근 제어: `gsb-app-acg`는 22/8080/8081을 작업자 IP만 허용. DB ACG는 10.0.1.0/24(앱 서브넷)만 허용.
실습형이라 LB와 HA(주+사본)는 생략했다. 실서비스로 가려면 ALB와 Redis/MySQL HA를 켜면 된다.

## 흐름

```
쓰기  클라이언트 ─① 승리 보고─▶ 게임 서비스(:8080) ─② 검증 후 POST /v1/scores (내부 토큰)─▶ 순위표 서비스(:8081)
      ─③ MySQL wins INSERT → 내 점수 구간 샤드 ZADD/ZINCRBY (구간 바뀌면 옛 샤드 ZREM)
읽기  클라이언트 ─④ GET /v1/scores · /v1/scores/{id}─▶ 순위표 서비스
      ─⑤ 최고 구간 샤드부터 ZREVRANGE · 내 샤드 ZREVRANK + 위쪽 샤드 ZCARD 합
```

- **점수는 서버가 정한다**: 게임 서비스가 `match_id`를 발급하고, 승리 보고는 자기 경기·1회·최소 경기 시간 경과일 때만 +1점이다. `/v1/scores` POST는 내부 토큰이 없으면 403을 돌려준다.
- **고정 파티션**: 점수 `[1,100] [101,200] … [901,∞)` 10개 샤드. `REDIS_SHARD_URLS`에 URL을 여러 개 주면 샤드 i는 `urls[i % n]`에 놓인다(레디스 여러 대로 확장).
- **순위**: 동점자는 같은 순위다. 순위 = 1 + 위쪽 샤드 인원(ZCARD, O(1)) + 내 샤드에서 나보다 높은 점수 수(ZCOUNT).
- **동점 표시 순서**: `lastwin:` 해시에 담긴 마지막 승리 시각이 이른 쪽을 위에 표시한다.
- **프로필 캐시**: 상위 10명 이름을 레디스 해시에 10분 TTL로 둔다. 캐시에 없으면 MySQL에서 읽는다.

## API

| | |
|---|---|
| `POST :8080/v1/users` `{user_id,name}` | 사용자 등록 |
| `POST :8080/v1/matches` `{user_id}` | 경기 시작 → `match_id` |
| `POST :8080/v1/matches/{id}/win` `{user_id}` | 승리 보고 (검증 후 +1) |
| `POST :8081/v1/scores` `{user_id,points}` | 내부 전용 (`X-Internal-Token`) |
| `GET  :8081/v1/scores` | 상위 10명 + 전체 인원 |
| `GET  :8081/v1/scores/{user_id}` | 내 순위·점수 + 앞뒤 4명 |
| `GET  :8081/v1/live` | 화면용: 상위 10명 + 샤드별 인원 + 최근 갱신 이벤트 50건 |
| `GET/POST :8080/v1/sim` `{on,rate}` | 봇 시뮬레이터 (시드 사용자가 실제 경로로 초당 rate 경기, 절반은 선두권) |

## 운영

```bash
./deploy.sh                                   # 코드 배포 + 스키마 + systemd 재시작
ssh -i game-score-board-key.pem root@$GSB_APP_IP
set -a; . /opt/gsb/gsb.env; cd /opt/gsb
venv/bin/python leaderboard.py selftest       # 임시 키로 샤딩·순위 정합성 검사
venv/bin/python leaderboard.py seed 500       # 데모 사용자 500명
venv/bin/python leaderboard.py rebuild 202611 # 장애 복구: MySQL wins 재생 → 정렬 집합 재구축
venv/bin/python leaderboard.py archive 202610 # 지난달 → leaderboard_history (cron 이 매달 자동 실행)
```

자격 증명은 `.env`(로컬)와 `/opt/gsb/gsb.env`(서버)에 있으며 git에서 제외된다.

## 정리 (과금 중지)

Server `gsb-app`(+공인 IP), Cloud DB for Redis `gsb-redis`, Cloud DB for MySQL `gsb-mysql`, ACG `gsb-app-acg`, 로그인 키 `game-score-board-key`, Redis Config Group `gsb-redis-cfg`.
