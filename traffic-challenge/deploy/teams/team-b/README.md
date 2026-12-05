# B팀 비동기 주문 및 공유 조회 캐시

B팀 `be.yaml`에서만 `TRAFFIC_ASYNC_ENABLED`와 `TRAFFIC_CACHE_ENABLED`를 켠다.
다른 팀 YAML은 변경하지 않는다. API 응답 필드와 HTTP 200/PENDING 계약을 유지한다.

## 동작과 장애 복구

- 주문·접수 시각·`payment_jobs`를 같은 MySQL 트랜잭션에 저장한 후 응답한다.
- `payment_jobs`는 transactional outbox이자 재시도 원장이다. Redis Streams는 유실/중복 가능한 작업 알림이다.
- 각 BE가 Stream을 읽고 DB의 조건부 UPDATE로 선점한다. Consumer group ACK를 신뢰하는 구조가 아니다.
  Stream은 10,000개로 정리하며, 놓친 알림은 DB 재검색으로 회복한다.
- BE당 결제 동시성 기본 80개, 초당 작업 시작 20개. 고정 BE 3개에서 동시성 최대 240개, 작업 시작 제한 합계는 초당 60개다.
  롤링 배포의 추가 파드와 종료 중인 파드까지 고려해 동시성과 DB 연결 총량을 재검토한다.
  이는 내부 작업 시작 제한이며 외부 결제의 초당 200건 처리 시작 한도를 변경하지 않는다.
- 임대는 8초, 갱신은 2초다. 만료되거나 소유자가 바뀐 작업의 결과는 DB에 반영하지 않는다.
- 결과 불명은 PENDING으로 유지하고 최대 4초 간격으로 재확인한다. 같은 결제 ID와 금액을 재사용한다.
- Redis 중단 시에도 DB에서 직접 작업을 선점한다. 단순 HTTP 오류를 최종 결제 실패로 확정하지 않는다.
- 신규 접수는 전체 PENDING 1,000건까지 허용한다. 짧은 DB 행 잠금으로 여러 BE의 접수 한도를 공유한다.
  한도 초과는 429와 Retry-After: 2. 기존 주문 ID의 재조회/재접수는 한도와 무관하게 가능하다.
- 상품·승인 집계는 두 번의 DB 조회로 생성한다. 별도 스케줄러가 1초마다 확인하고 생성 후 3초가 지나면 갱신한다.
  Redis 갱신 잠금(10초)으로 BE 간 중복 집계를 제한하고, Lua에서 잠금 소유권·스냅샷 시각을 검사한 뒤 원자적으로 게시한다.
  이전 소유자는 새 잠금을 삭제하거나 오래된 결과를 덮어쓸 수 없다. 게시가 거부되면 로컬 결과도 버린다.
- 스냅샷 생성 시각은 DB 조회 시작 시각이다. 조회 자체가 8초 이상 걸린 결과도 게시/응답하지 않는다.
  TTL은 8초이며 로컬·공유 데이터 모두 나이 8초 미만만 제공한다. 유효 캐시는 갱신 중에도 잠금 없이 읽는다.
  초기 캐시 생성 중이거나 갱신 실패로 유효 데이터가 없으면 503과 Retry-After: 1을 반환한다.
- Redis 장애 시에도 BE 내부 갱신은 한 번만 수행하고 3초 주기로 갱신한다. DB 오류 시 1초간 재시도를 제한한다.
  주문 가격은 계속 DB에서 확정한다. 승인마다 캐시를 삭제하지 않으므로 주문 폭주가 집계 폭주로 이어지지 않는다.
- Redis는 선택적 가속기라 health 응답에 포함하지 않는다. Redis 다운 때문에 정상 DB fallback까지 차단하지 않는다.

## BE 1개 종료에 대비한 구성

- BE 기본 복제본은 3개다. 1개 종료 후 기존 BE 2개가 요청과 미완료 결제를 계속 처리하도록 한다.
- BE당 CPU request는 500m, limit은 1코어다. 메모리 request 512Mi/limit 1Gi와 Hikari 최대 10/최소 유휴 5는 유지한다.
  정상 시 BE CPU 예약량은 총 1.5코어, 메모리 예약량은 1.5Gi다. JVM별 메모리 여유를 줄이지 않는다.
- `maxUnavailable: 0`, `maxSurge: 1`로 설정해 롤링 배포에서 새 BE가 준비되기 전에 기존 BE를 줄이지 않는다.
  종료 중이 아닌 파드는 최대 4개이며 종료 유예 중인 파드도 별도로 자원을 사용할 수 있다.
  DB 연결은 정상 시 최대 30개이고 배포 중에는 추가/종료 중 파드의 연결까지 고려한다.
- startup probe는 `/actuator/health/liveness`로 프로세스 기동 상태를 확인한다.
  readiness probe는 `/actuator/health/readiness`에서 `readinessState,catalogCache`를 확인한다.
  이 그룹 설정은 B팀 YAML에만 있으며 캐시를 사용하지 않는 팀에는 적용하지 않는다.
- 캐시 health는 로컬 스냅샷이 생성되고 나이가 8초 미만인지만 확인한다. probe가 DB/Redis 조회나 갱신을 일으키지 않는다.
  캐시가 없거나 만료되면 503, 유효하면 UP이다. readiness가 실패하는 동안에도 백그라운드 갱신은 계속된다.
  Redis 장애 자체로 readiness를 실패시키지 않으며 DB fallback으로 만든 유효 로컬 캐시도 허용한다.
- readiness는 2초 주기, timeout 1초, 연속 2회 실패 시 트래픽 대상에서 제외한다. 실제 전파 시간은 별도로 측정한다.
  startup probe의 허용 시간과 종료 유예 60초는 서비스 복구 시간 보장이 아니다.
- 테스트 환경에서 40방문/초 부하 중 BE 컨테이너 1개를 실제 강제 종료하고 상품 조회 성공률/p95,
  주문 접수·상태·승인 처리의 정상화 시간을 확인한다. 정상 종료를 기다리는 Pod 삭제와 강제 종료를 구분한다.
  결제 후 DB 반영 전 종료된 작업이 임대 만료 후 회수되고 주문 유실·중복 승인이 없는지도 외부 원장과 대조한다.
  60초 복구 달성은 이 장애 실측으로 검증하며 파드 Running/Ready만으로 판정하지 않는다.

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
- `traffic_catalog_snapshot_age_seconds`: BE 로컬 스냅샷의 실제 나이. 초기 데이터가 없으면 NaN이다.
- `traffic_order_state_reflection_seconds`: 외부 승인 시각부터 DB APPROVED 커밋 후까지의 지연.
  롤백은 성공으로 기록하지 않는다. 이 지표만으로 API 응답 시각까지 보장하지 않으며 운영진 원장/API 대조가 필요하다.
- 주문 승인 후 캐시 반영까지는 상태 반영 지연 + 집계 갱신/조회 지연이다.
  10초/30초는 TTL로 보장하는 수치가 아니며 API 응답과 원장 시각을 대조해 측정한다.
- 운영진에게 Prometheus의 BE Service 단일 주소 수집을 Pod별 수집으로 전환 가능한지 확인한다.
- 단일 Redis/PVC는 HA 구성이 아니다. AOF everysec도 무손실 보장이 아니며 MySQL outbox가 복구 근거다.
- 기본 설정값은 부하 검증 전 시작값이다. 실제 성능/10초·30초 최신성 목표 달성을 보장하는 측정 결과는 아직 없다.

## 운영진과 함께 수행할 테스트 간 초기화 절차

공식 측정 중에는 수행하지 않는다. 아래는 운영진이 데이터·결제 원장을 초기화하도록 승인한 테스트 사이의 절차다.
기존 주문을 임의 삭제하거나 캐시만 초기화하여 이전 테스트 영향을 숨기면 안 된다.

1. 부하 발생기와 신규 요청을 중지한다. 적용된 BE replicas/이미지/설정을 기록한다.
2. 운영진과 협의해 `kubectl -n team-b scale deployment/be --replicas=0`으로 BE 전체를 중지한다.
   Pod가 모두 종료될 때까지 기다려 소비자·발행자·캐시 갱신자·임대 갱신자가 남지 않도록 한다.
   외부로 전송된 결제는 BE 종료 후에도 처리될 수 있으므로 운영진이 외부 진행 작업과 원장 초기화를 조정한다.
3. 운영진의 주문 데이터 초기화와 함께 `payment_jobs`도 비운다. 주문 삭제 시 FK CASCADE로 삭제되지만,
   주문을 남기는 초기화 방식이면 작업을 어떻게 정리할지 운영진과 맞춘다. `payment_admission`의 id=1 행은 유지한다.
4. BE가 완전히 중지된 상태에서 B팀 Redis 키만 제거한다.
   `kubectl -n team-b exec redis-0 -- redis-cli DEL traffic:b:catalog:v1 traffic:b:catalog:refresh traffic:b:payments`
   FLUSHALL/FLUSHDB를 사용하지 않는다. 재시작 시 로컬 캐시와 Stream 커서도 새로 시작한다.
5. 운영진과 시드 주문 수·승인 상태·기준 거래액·외부 원장을 검증한다. 새 테스트의 주문 ID를 재사용하지 않는다.
6. 기록한 복제본 수(기본 3개)로 BE를 재개하고 rollout/상태 확인 후 2분간 조회를 예열한다.
   예열은 채점에서 제외한다. 캐시 age와 상품 전체 배열·기준 거래액을 확인한 후 다음 부하를 시작한다.

Redis TTL이 짧더라도 초기화 중인 DB 결과를 다시 캐싱하거나 예전 결제를 재시도하지 않도록 위 순서를 지킨다.
