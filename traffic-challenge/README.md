# 트래픽 버티기 챌린지

한 팀의 초기 커머스 환경이다. 브라우저는 Nginx를 통해 Spring Boot에 요청하고, Spring Boot는 MySQL에서 상품·주문·접속 정보를 읽고 FastAPI에 동기로 결제를 요청한다. 결제 승인은 운영진 서비스의 독립된 SQLite 원장에 기록된다.

## 로컬 실행

Docker Compose를 사용할 수 있는 환경에서 이 디렉터리로 이동해 실행한다.

```sh
docker compose up --build -d
docker compose ps
```

- [상점](http://localhost:18800)에서 상품을 선택하고 주문한다. 기본 결제 처리 지연은 2~10초다.
- [운영진 팀 비교 화면](http://localhost:18800/ops.html)에서 세 팀의 상점과 누적 승인 거래액을 확인한다. 로컬 기본값은 A팀 한 곳이다. 행사 때 각 팀의 상점 주소를 입력하고 적용한 뒤 현재 URL을 공유한다.
- [User API 명세](http://localhost:18801/swagger-ui.html)와 [Payment API 명세](http://localhost:18802/docs)에서 요청·응답을 확인한다.
- [Spring 메트릭](http://localhost:18801/actuator/prometheus)에서 수집 가능한 지표를 확인한다.

MySQL과 결제 원장은 각각 별도 볼륨에 저장한다. 종료할 때는 `docker compose down`을 실행한다. 재시작하면 기존 주문과 승인 내역을 이어서 사용한다.

## 로컬 모니터링

Compose를 실행하면 [Grafana 팀 대시보드](http://localhost:18803/d/challenge-store)와 [Prometheus 수집 상태](http://localhost:18804/targets)가 함께 열린다. 실행 중인 앱에 모니터링만 추가할 때는 `docker compose up -d prometheus grafana`를 사용한다. Grafana는 로컬에서 로그인 없이 조회할 수 있다.

Prometheus는 5초마다 Spring Actuator 지표를 수집한다. API 요청량과 P95는 실제 요청이 들어온 뒤 표시된다. 사전 관찰이 끝나면 Grafana 시간 범위를 관찰 시작·종료 시각으로 고정해 같은 구간을 다시 볼 수 있다. 수집 기록은 Compose 볼륨에 저장한다.

## 백엔드 개발

상점 API는 Java 21과 Spring Boot 4.2.0을 사용한다. IntelliJ에서 `traffic-challenge-be/build.gradle.kts`를 Gradle 프로젝트로 연결하고 Gradle JVM을 JDK 21로 지정한다. 해당 디렉터리에서 `./gradlew clean build`로 테스트와 패키징을 실행한다.

## 참가팀과 운영진 코드

| 디렉터리 | 역할 |
| --- | --- |
| traffic-challenge-fe | 상품 목록·상세, 실시간 현황, 주문 상태를 보여주는 웹 앱 |
| traffic-challenge-be | 상품·세션·주문·통계 API, MySQL 스키마와 초기 상품 데이터 |
| traffic-challenge-payment | 운영진 결제 API, 중복 승인 방지, 처리 제한과 결제 원장 |

주문 한 건은 상품 한 개를 구매한다. 브라우저가 생성한 주문 UUID를 결제 ID로도 사용하며 가격은 서버가 상품 데이터에서 결정한다. 응답이 끊겨도 기존 ID로 조회하거나 재시도할 수 있다. 브라우저는 10초마다 탭별 접속 신호를 보내고, 서버는 최근 30초 안에 활동한 사용자 수를 집계한다.

로컬 Compose는 한 팀 기준이다. 행사에서는 팀마다 독립적인 결제 용량과 원장을 배정한다. 운영진은 각 결제 인스턴스를 단일 프로세스로 실행하며, 초당 시작 건수와 대기열 용량은 구성값으로 관리한다. 기본 시작률 한도인 초당 1,000건의 달성 여부는 행사 환경 리허설에서 측정한다. 운영 규칙은 [설계 문서](docs/design.md)에 정리했다.
