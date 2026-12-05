# B팀 비동기 주문 및 공유 조회 캐시

B팀 `be.yaml`에서만 `TRAFFIC_ASYNC_ENABLED`와 `TRAFFIC_CACHE_ENABLED`를 켠다.
다른 팀 YAML은 변경하지 않는다. API 응답 필드와 HTTP 200/PENDING 계약을 유지한다.

## 동작과 장애 복구

- 주문·접수 시각·`payment_jobs`를 같은 MySQL 트랜잭션에 저장한 후 응답한다.
- `payment_jobs`는 transactional outbox이자 재시도 원장이다. Redis Streams는 유실/중복 가능한 작업 알림이다.
- 각 BE가 Stream을 읽고 DB의 조건부 UPDATE로 선점한다. Consumer group ACK를 신뢰하는 구조가 아니다.
  Stream은 10,000개로 정리하며, 놓친 알림은 DB 재검색으로 회복한다.
- BE당 결제 동시성 기본 80개, 초당 작업 시작 20개. 고정 BE 2개 기준이며 복제본을 추가하면 총량도 재검토한다.
- 임대는 8초, 갱신은 2초다. 만료되거나 소유자가 바뀐 작업의 결과는 DB에 반영하지 않는다.
- 결과 불명은 PENDING으로 유지하고 최대 4초 간격으로 재확인한다. 같은 결제 ID와 금액을 재사용한다.
- Redis 중단 시에도 DB에서 직접 작업을 선점한다. 단순 HTTP 오류를 최종 결제 실패로 확정하지 않는다.
- 신규 접수는 전체 PENDING 1,000건까지 허용한다. 짧은 DB 행 잠금으로 여러 BE의 접수 한도를 공유한다.
  한도 초과는 429와 Retry-After: 2. 기존 주문 ID의 재조회/재접수는 한도와 무관하게 가능하다.
- 상품·승인 집계는 두 번의 DB 조회로 생성한다. Redis TTL 5초, BE 로컬 재사용 1초, 공유 데이터 나이 상한 8초.
  Redis 장애 시 BE별 단일 갱신으로 DB 재집계 폭주를 제한한다. 주문 가격은 계속 DB에서 확정한다.
- Redis는 선택적 가속기라 health 응답에 포함하지 않는다. Redis 다운 때문에 정상 DB fallback까지 차단하지 않는다.

## 배포 순서

공식 테스트 중에는 실행하지 않는다. CI 배포와 설정 적용을 겹치지 않는다.

1. 팀 kubeconfig/context와 namespace를 확인한다.
2. `kubectl -n team-b apply --dry-run=server -f traffic-challenge/deploy/teams/team-b/redis.yaml`
3. 같은 Redis YAML을 실제 적용하고 StatefulSet 준비와 PVC 바인딩을 확인한다.
4. 백엔드 코드를 `week08/team-b`에 반영하여 CI 배포가 끝날 때까지 기다린다.
5. `bash traffic-challenge/deploy/teams/apply.sh team-b be --dry-run`
6. `bash traffic-challenge/deploy/teams/apply.sh team-b be`

기본 StorageClass를 사용하는 Redis PVC 1Gi가 필요하다. 새 StatefulSet/Service/PVC 생성 권한도 필요하다.
BE가 B팀 전용 SQL(`schema-team-b.sql`)을 실행해 신규 테이블만 생성한다. 기존 주문/PVC는 지우지 않는다.
`redis.yaml`은 apply.sh의 기존 서비스 목록에 포함되지 않으므로 별도로 적용한다.
기능을 되돌릴 때 미처리 주문을 남긴 채 플래그를 끄지 않는다. 기존 동기 모드의 복구 대기도 확인한다.

## 검증과 관측

- 동일 ID 재접수, 다른 상품으로 동일 ID 충돌, Redis 중단, 결제 후 DB 기록 전 BE 종료를 검증한다.
- 공식 부하 조건(40방문/초, 주문 약 8건/초)에서 승인 처리량·최장 대기·조회 P95·정합성을 확인한다.
- BE 강제 종료 후 남은 BE가 임대 만료 작업을 회복하고 승인 결과를 반영하는지 확인한다.
- `traffic_payment_inflight`, `traffic_catalog_cache_total{result=...}`, 기존 pending/approval 지표를 확인한다.
- 운영진에게 Prometheus의 BE Service 단일 주소 수집을 Pod별 수집으로 전환 가능한지 확인한다.
- 단일 Redis/PVC는 HA 구성이 아니다. AOF everysec도 무손실 보장이 아니며 MySQL outbox가 복구 근거다.
- 기본 설정값은 부하 검증 전 시작값이다. 실제 성능/10초·30초 최신성 목표 달성을 보장하는 측정 결과는 아직 없다.
