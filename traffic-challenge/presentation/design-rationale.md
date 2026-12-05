# B팀 설계 근거 — 트래픽 버티기 챌린지

- 팀: B팀 (team-b)
- 기준 코드·설정: `week08/team-b` 브랜치, 커밋 `02f4cfd` (2026-12-05 17:18 KST)
  - 비동기 주문·공유 조회 캐시 도입: `6d7a546`
  - 캐시 갱신·실시간성 지표 보강: `6badb3a`
  - BE 3개·캐시 readiness 적용: `02f4cfd`
- 테스트에 사용한 이미지: (확인 필요) `kubectl -n team-b get deploy be -o jsonpath='{.spec.template.spec.containers[0].image}'`
- 변경한 설정 파일: `traffic-challenge/deploy/teams/team-b/be.yaml`, `redis.yaml`, `README.md`
- 변경한 구성도: `architecture.png` (원본: `architecture.html`, 발표 페이지: `team-b-presentation.html`)

> 개선 전/후 수치는 팀이 Grafana(Prometheus)와 직접 호출로 측정한 값입니다. "계산"으로 표시한 값은 부하 조건으로 계산한 예상치이며, 관측값과 구분했습니다.

---

## 요약

| 채점 항목 | 개선 항목 | 개선 전 → 개선 후 (같은 저부하 구간) | 목표 |
|---|---|---|---|
| 상품 전체조회 성능 (30) | 3. 상품 목록 스냅샷 캐시 | 목록 p95 110–207ms → 45ms, 성공률 100% | 성공률·p95 |
| 주문·결제 처리 품질 (35) | 1. 주문 즉시 접수, 2. 결제 비동기 병렬 처리 | 주문 접수 p95 9.65초 → 33ms, 중복 결제 0건 | 처리량·승인 지연·미처리 |
| 실시간성 (15) | 2, 3 | 상태 반영 p95 0.009초, 거래액 반영 1–2초 | 10초 / 30초 |
| 장애 자동 복구 (20) | 4. BE 3개 다중화 | BE 1개 종료 후 16초 만에 Ready 3/3, 성공률 100% | 60초 |

---

## 아키텍처

### 시스템 구성

![B팀 개선 아키텍처](./architecture.png)

- 부하(k6)는 FE를 거치지 않고 BE Service를 직접 호출합니다.
- BE 3개는 각각 API와 결제 워커를 함께 실행합니다.
- 주문과 결제 작업(`payment_jobs`)의 원천은 MySQL이고, Redis는 조회 스냅샷 공유와 워커 알림에만 씁니다.
- 결제 FastAPI, Prometheus, Grafana, k6는 운영 워커에 있으며 변경하지 않았습니다.

### 주문부터 승인까지의 흐름

```mermaid
sequenceDiagram
    autonumber
    participant C as 클라이언트(k6)
    participant API as BE API
    participant DB as MySQL
    participant R as Redis Stream
    participant W as 결제 워커(BE)
    participant PG as 결제 FastAPI
    C->>API: POST /api/orders (orderId, productId)
    API->>DB: 주문 + payment_jobs 저장 (한 트랜잭션)
    API-->>C: 200 PENDING
    W->>DB: 0.5초마다 due 작업 조회
    W->>R: 작업 알림 게시 / 읽기
    W->>DB: 조건부 UPDATE로 선점 (lease 8초)
    W->>PG: 결제 요청 (paymentId = orderId)
    Note over W,DB: 처리 중 2초마다 lease 연장
    PG-->>W: 승인 (2–10초 후)
    W->>DB: status = 'PENDING' 조건으로 APPROVED 기록, 작업 삭제
    C->>API: GET /api/orders/{orderId}
    API->>DB: 상태 조회 (캐시 없음)
    API-->>C: APPROVED
```

### BE 1개 종료 시 회수 흐름

```mermaid
sequenceDiagram
    autonumber
    participant B1 as BE-1
    participant DB as MySQL
    participant B2 as BE-2
    participant PG as 결제 FastAPI
    B1->>DB: 작업 선점 (lease 8초)
    B1->>PG: 결제 요청 (paymentId = orderId)
    Note over B1: 컨테이너 종료
    Note over DB: lease 연장이 멈추고 8초 뒤 만료
    B2->>DB: 만료된 작업 선점
    B2->>PG: 같은 paymentId·금액으로 재요청
    PG-->>B2: 기존 결제 결과 재사용
    B2->>DB: status = 'PENDING' 조건으로 한 번만 기록
```

### 상품 목록 조회 흐름

```mermaid
sequenceDiagram
    autonumber
    participant C as 클라이언트
    participant API as BE API
    participant S as 스냅샷 스케줄러(BE)
    participant R as Redis
    participant DB as MySQL
    loop 1초마다 확인, 3초 지나면 갱신
        S->>R: 갱신 잠금 획득 (10초)
        S->>DB: 상품 조회 + GROUP BY 집계
        S->>R: Lua로 소유권·시각 확인 후 스냅샷 게시
    end
    C->>API: GET /api/products
    API-->>C: 8초 미만 스냅샷 응답 (없으면 503, Retry-After 1)
```

---

## 개선 1. 주문 즉시 접수

### 발견한 문제
- `POST /api/orders`가 PENDING을 저장한 뒤, 같은 요청 스레드에서 외부 결제(`payments.submit()`)가 끝날 때까지 기다렸습니다. (`OrderService.place()`)
- 관측: 주문 응답 p95 9.60초가 외부 결제 `POST /payments` p95 9.60초와 같았습니다(14:45–14:55). 주문 응답 시간의 대부분이 결제 대기였습니다.
- 계산: 폭주 때 주문 약 8건/초 × 결제 평균 6초 ≈ Tomcat 스레드 48개가 결제를 기다리며 묶입니다(최대 50개). 결제 대기가 상품 조회 스레드까지 잠식할 수 있습니다.

### 선택한 개선 방법과 이유
- 주문, 접수 시각, 결제 작업(`payment_jobs`)을 한 MySQL 트랜잭션에 저장한 뒤 바로 200(PENDING)을 반환합니다. 결제는 백그라운드 워커가 처리합니다. (`TRAFFIC_ASYNC_ENABLED=true`)
- 클라이언트는 같은 주문 ID로 `GET /api/orders/{id}`를 조회해 결과를 확인합니다. API 응답 필드와 200/PENDING 계약은 그대로 유지했습니다.
- 비교한 대안
  - Tomcat 스레드·Hikari 증설: 대기 시간은 그대로 남고 DB 부담만 늘어 선택하지 않았습니다.
  - 가상 스레드만 적용: 스레드 고갈은 줄지만 응답이 여전히 9초대라 선택하지 않았습니다.

### 개선 전후 결과
| 지표 | 개선 전 (동기, 16:11) | 개선 후 (비동기) |
|---|---|---|
| `POST /api/orders` p95 | 9.65초, 즉시 APPROVED | 33ms, 즉시 PENDING |
| 미처리 PENDING | 7 | 5 |
| 중복 결제 | — | 0건 |

- 측정 조건: 같은 저부하 구간(주문 약 0.5건/초). 폭주 구간은 아직 측정하지 않았습니다.

### 감수한 단점·한계
- 클라이언트가 결과를 한 번 더 조회해야 합니다. API 계약상 PENDING 응답 후 재조회가 허용되고, 실제 승인 없이 성공으로 응답하지 않으므로 실격 규칙에도 걸리지 않습니다.
- 플래그가 꺼지면 동기 방식으로 돌아갑니다. 배포 후 Pod 환경변수에 플래그가 들어갔는지 확인해야 합니다.

---

## 개선 2. 결제 비동기 병렬 처리

### 발견한 문제
- 기존 복구 루프(`recoverPending()`)는 1초마다 PENDING 주문을 1건씩 차례로 결제했습니다. 계산: 건당 평균 6초면 초당 약 0.17건이라, 폭주 8건/초를 따라가지 못하고 5분 동안 약 2,400건이 쌓입니다.
- 새 주문이 `nextCheck = now + 45s`로 저장되어, 비동기로만 바꾸면 모든 결제가 45초 늦게 시작되는 구조였습니다.

### 선택한 개선 방법과 이유
- `payment_jobs`를 영속 작업 큐(트랜잭션 outbox)로 쓰고, Redis Stream은 작업이 생겼다는 알림으로만 씁니다. Redis가 없어도 BE가 0.5초마다 DB를 직접 확인해 작업을 가져옵니다.
- BE마다 가상 스레드로 최대 80건을 동시에 처리하고, 초당 20건까지 새로 시작합니다. (BE 3개 합계 240건, 초당 60건)
- 작업을 맡은 BE는 8초 lease를 2초마다 연장합니다. BE가 종료되면 lease가 끝난 뒤 다른 BE가 이어받습니다. 결과는 lease를 가진 BE만 `status='PENDING'` 조건으로 한 번만 기록합니다.
- 외부 결제 결과가 불확실하면(타임아웃 등) 실패로 확정하지 않고 PENDING으로 둔 채 2초 뒤, 이후 4초 간격으로 다시 확인합니다. 같은 paymentId와 금액을 재사용해 이중 결제를 막습니다.
- 대기 PENDING이 1,000건을 넘으면 새 주문은 429(Retry-After: 2)로 거절합니다.
- 비교한 대안
  - Redis만 큐로 사용: Redis 데이터가 사라지면 접수한 주문이 유실될 수 있어(실격 사유) 선택하지 않았습니다.
  - lease를 45초로 길게 설정: 장애 BE가 맡던 결제를 회수하는 시간이 길어져 선택하지 않았습니다.

### 개선 전후 결과
| 지표 | 개선 전 | 개선 후 |
|---|---|---|
| 접수 → APPROVED | 9.6초 | 6.7–7.5초 (외부 결제 2–10초가 대부분) |
| 외부 승인 → 상태 반영 (`traffic_order_state_reflection_seconds`) | 지표 없음 | p95 0.009초, p99 0.010초 |
| 중복 결제 | — | 0건 |

- 목표 달성 여부: 상태 반영 10초 목표를 달성했습니다(저부하 관측).
- 남은 문제: 폭주 구간의 승인 처리량과 최장 대기는 아직 측정하지 않았습니다. 배포 직후 쌓인 PENDING을 처리하는 동안 DB CPU가 순간 7.28코어까지 올랐다가 0.12코어로 돌아왔습니다. 밀린 작업이 몰리는 구간은 리허설에서 확인이 필요합니다.

### 감수한 단점·한계
- lease 연장이 작업마다 DB 쓰기를 만듭니다.
- Redis와 DB 두 경로를 함께 운영해야 합니다.
- 접수가 `payment_admission` 행 잠금으로 직렬화됩니다. 접수량이 초당 수 건 수준이라 비용은 작다고 판단했습니다.
- 주문의 원천을 MySQL 하나로 두어야 유실과 중복을 막을 수 있어서, 위 비용을 감수했습니다.

---

## 개선 3. 상품 목록 스냅샷 캐시

### 발견한 문제
- `GET /api/products`가 상품마다 판매 수·금액을 따로 집계했습니다(N+1, `ProductService.withSales()`). `/api/statistics/sales`는 매번 전체 승인 주문을 합산했습니다.
- 관측(14:45–14:55): 목록 p95 112ms, 거래액 107ms, 상세 8ms였습니다. DB CPU 최댓값은 1.66코어로 팀 컨테이너 중 가장 높았습니다(BE 0.11, FE 0.0008).

### 선택한 개선 방법과 이유
- 스케줄러가 1초마다 확인해 3초가 지나면 상품 목록 스냅샷을 다시 만듭니다. 상품 조회와 `GROUP BY` 집계, 두 번의 쿼리로 만듭니다. (`CatalogCache`)
- Redis 잠금(10초)으로 BE 3개 중 하나만 집계하고, Lua로 잠금 소유권과 스냅샷 시각을 확인한 뒤 게시합니다. 결과는 Redis와 각 BE 메모리에 둡니다.
- 8초 미만의 스냅샷만 응답하고, 유효한 스냅샷이 없으면 503(Retry-After: 1)을 반환합니다. `/sales`도 같은 스냅샷에서 합산합니다. Redis 장애 시에는 BE마다 3초 주기로 직접 갱신합니다.
- 주문 상태 조회(`GET /api/orders/{id}`)는 캐시하지 않고 항상 DB에서 읽습니다.
- 비교한 대안
  - 집계 테이블(product_stats): 더 근본적이지만 승인 경로를 바꾸고 초기화 때마다 다시 계산해야 해서 이번에는 선택하지 않았습니다.
  - BE 메모리 캐시만 사용: BE마다 집계가 돌고 거래액이 BE마다 다르게 보일 수 있어 선택하지 않았습니다.

### 개선 전후 결과
| 지표 | 개선 전 (16:11 및 직접 호출) | 개선 후 |
|---|---|---|
| `GET /api/products` p95 | 110–207ms | 45ms (p50 29ms, 성공률 100%) |
| `GET /api/statistics/sales` p95 | 209ms | 34ms |
| `GET /api/products/{id}` p95 | 48ms | 40ms |
| 승인 → 누적 거래액 반영 | — | 1–2초 |
| DB CPU (같은 부하) | 1.10코어 | 0.12코어 |

- 목표 달성 여부: 거래액 반영 30초 목표를 달성했습니다(저부하 관측).
- 남은 문제: 폭주 구간에서 스냅샷 나이(`traffic_catalog_snapshot_age_seconds`)가 8초에 닿아 503이 발생하는지 확인이 필요합니다.

### 감수한 단점·한계
- 누적 거래액이 최대 약 8초 늦게 보입니다. 거래액 반영 기준이 30초라 범위 안이라고 판단했습니다.
- DB가 느려져 집계가 8초를 넘기면 상품 목록이 잠시 503이 될 수 있습니다. 오래된 집계를 내보내는 것보다 짧게 거절하는 쪽을 선택했습니다.

---

## 개선 4. BE 3개 다중화

### 발견한 문제
- BE가 1개라서 8분 시점에 BE 컨테이너가 종료되면 서비스 전체가 중단됩니다.

### 선택한 개선 방법과 이유
- BE를 3개로 운영합니다(BE당 CPU requests 500m, limit 1코어). 1개가 종료되어도 남은 2개가 요청과 미완료 결제를 이어받습니다.
- readiness는 `/actuator/health/readiness`에서 캐시 스냅샷 준비 여부까지 확인합니다(2초 주기, 2회 실패 시 제외). 새 BE는 스냅샷이 준비된 뒤에 트래픽을 받습니다.
- 롤링 배포는 `maxSurge: 1`, `maxUnavailable: 0`으로 설정해, 새 BE가 준비되기 전에 기존 BE를 줄이지 않습니다. 종료 유예는 60초(워커 종료 대기 40초)입니다.
- 비교한 대안
  - BE 2개: 장애 중 남은 1개가 모든 요청과 결제를 혼자 처리해야 해서 3개로 늘렸습니다.
  - HPA 자동 확장: 병목이 BE CPU가 아니고(실측 0.11코어), 확장에 걸리는 시간이 폭주 5분에 비해 길어서 고정 개수를 선택했습니다.

### 개선 전후 결과
| 지표 | 개선 전 | 개선 후 |
|---|---|---|
| BE 1개 종료 시 | BE 1개라 전체 중단 | 17:34:41 종료 → 17:34:57 Ready 3/3 (16초) |
| 해당 구간 성공률 | — | 조회 165건·주문 성공률 100% |

- 목표 달성 여부: 60초 안 정상화 목표를 달성했습니다(관측).
- 남은 문제: 이번 측정이 Pod 삭제(정상 종료)였는지 컨테이너 강제 종료였는지 기록이 필요합니다. 공식 테스트는 강제 종료라서 같은 방식으로 다시 확인하겠습니다.

### 감수한 단점·한계
- DB 커넥션이 합계 30개로 늘었습니다(BE당 Hikari 10개). MySQL 기본 연결 한도(151) 안이라 문제없다고 판단했습니다.
- Prometheus가 BE Service 주소 하나로 수집해서 Pod별 지표가 나뉘지 않습니다. Pod 수는 `kube_deployment_status_replicas_ready`로 따로 확인합니다.

---

## 측정 조건과 한계
- 개선 전/후 비교는 같은 저부하 구간(주문 약 0.5건/초)에서 측정했습니다. 공식 부하(평시 27 RPS, 폭주 216 RPS)에서의 값은 아직 측정하지 않았습니다.
- 개선 전 값은 두 시점에서 측정했습니다. 14:45–14:55(퀴즈 구간: 9.60초, 112ms, DB 1.66코어)와 16:11(9.65초, 111ms, DB 1.10코어)입니다. 전/후 비교 표에는 16:11 값과 직접 호출 값을 사용했습니다.
- Prometheus는 BE Service 단일 타겟을 수집합니다. Tomcat·Hikari 같은 BE 지표는 3개 Pod 전체가 아니라 수집 시점에 응답한 한 Pod의 값일 수 있습니다.
- 계산값(스레드 48개, 초당 0.17건, 적체 2,400건)은 부하 조건으로 계산한 예상치입니다.

## 실격 방지 확인
- 이중 결제 방지: 같은 paymentId(=orderId)와 금액을 재사용하고, 결과는 `status='PENDING'` 조건으로 한 번만 기록합니다.
- 미승인 성공 응답 없음: 접수 응답은 PENDING이며, 외부 승인 후에만 APPROVED가 됩니다. 불확실한 결과는 FAILED로 확정하지 않습니다.
- 주문 유실 방지: 주문과 결제 작업을 같은 트랜잭션에 저장한 뒤 응답합니다. BE가 종료되면 lease 만료 후 다른 BE가 회수합니다.
- 테스트 사이 초기화: BE를 0개로 내린 뒤 `payment_jobs`를 정리하고, B팀 Redis 키 3개만 삭제하고, 시드 데이터를 검증한 다음 BE 3개로 재개합니다. 운영진과 함께 진행하며 공식 측정 중에는 수행하지 않습니다.
- 공식 테스트 중에는 코드와 설정을 변경하지 않습니다.
