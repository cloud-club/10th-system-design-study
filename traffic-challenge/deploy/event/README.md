# 트래픽 챌린지 배포

워커 라벨은 `challenge-worker=team-a|team-b|team-c|ops`를 사용한다. 각 팀의 FE·BE·MySQL은 팀 워커에서, 팀별 결제 FastAPI와 원장은 각각의 `team-*-payment` 네임스페이스에서 ops 워커를 사용한다. Prometheus·Grafana·k6는 `ops`에 배치한다.

## 운영자 최초 설정

1. 이 브랜치의 FE, BE, payment, load-runner와 두 Actions 워크플로를 함께 develop에 PR 머지한다. 네 이미지 게시가 모두 완료된 머지 SHA를 사용한다.
2. 이 디렉터리에서 아래 명령을 실행한다. kubeconfig는 현재 클러스터 전용 파일을, 레지스트리는 워커에서도 접근 가능한 공개 호스트를 사용한다. Docker는 해당 호스트에 미리 로그인한다. 기존 단일 팀용 Terraform 상태 파일은 사용하지 않는다.

```bash
export TF_VAR_kubeconfig_path="/absolute/path/to/kubeconfig"
export TF_VAR_registry_host="traffic-challenge.cr.gabiacloud.com"
export TF_VAR_image_tag="<40자리 머지 SHA>"
export KUBECONFIG="$TF_VAR_kubeconfig_path"
terraform init
./prepare.sh
terraform plan -out=baseline.tfplan
terraform apply baseline.tfplan
kubectl get pods -A -o wide
```

서비스는 ClusterIP로 생성한다. 로컬 운영 화면은 FE를 18800:80, ops/load-runner를 18805:8090, ops/grafana를 18803:3000으로 각각 포트포워딩한다. Prometheus와 Grafana의 로컬 데이터는 Pod 교체 시 초기화된다.

## 팀별 배포

- 동일한 기준 커밋에서 `week08/team-a`, `week08/team-b`, `week08/team-c` 브랜치를 생성한다. 각 브랜치에는 PR 머지 필수 규칙을 설정하고 워크플로 파일 변경은 운영자가 리뷰한다. 기존 저장소 변수 GABIA_REGISTRY_HOST와 게시용 시크릿 두 개를 사용한다.
- 저장소 관리자가 행사 시작 전 `./setup-environments.sh`를 실행한다. 팀별 GitHub Environment를 만들고 해당 팀 브랜치 하나만 허용한 뒤, 네임스페이스 전용 토큰을 환경 시크릿에 등록한다. 기존 환경에 다른 브랜치가 허용돼 있으면 발급을 중단한다. 토큰 요청 기간은 8시간이며 실제 유효기간은 클러스터 정책을 따른다. 만료 시 같은 명령으로 갱신한다.
- FE·BE 변경이 팀 브랜치에 반영되면 JS 구문 검사와 Spring 테스트 후 두 이미지를 팀별 저장소에 게시한다. 배포는 이미지 digest를 사용하며 BE 준비 완료 후 FE를 갱신한다. 실패한 실행은 동일 커밋에서 다시 시도할 수 있다.
- 운영자가 초기 Terraform 구성을 재적용하면 FE·BE 이미지가 기준 SHA로 돌아갈 수 있다. 팀 작업 중에는 기본 구성을 다시 적용하기 전에 plan의 이미지 변경을 확인한다.
- 공식 측정 직전 각 팀의 `store-rollout` RoleBinding을 삭제하면 배포 권한이 회수된다. 이미 시작된 롤아웃의 완료를 확인한 뒤 측정한다. HPA와 Kubernetes 컨트롤러는 별도 계정으로 동작한다.


## USE 모니터링

- 대시보드: `https://1.201.114.63:8082/grafana/d/challenge-use`. 기존 상점 대시보드 상단에도 링크가 있다.
- 필터: 앱 팀은 Spring/MySQL, 네임스페이스는 컨테이너, 워커는 노드 지표에 적용한다.
- CPU 실제 사용·예약·상한·스로틀링, Working Set/Heap/GC, Tomcat/Hikari 사용·대기·타임아웃, DB 커밋/롤백 명령률·행 잠금, 디스크/네트워크·재시작/OOM을 제공한다.
- `prometheus-use`는 신규 USE 지표를 수집한다. 기존 `prometheus`와 k6 remote write는 유지한다. 신규 지표는 배포 시점부터 존재하며 과거 부하 구간을 소급 수집하지 않는다.
- 수집: Spring 5초, node-exporter/cAdvisor/kube-state-metrics/MySQL 15초. 신규 TSDB는 5Gi PVC, 7일/4GB 보존 상한을 사용한다.
- `monitoring/use-resources.json`을 Terraform `kubernetes_manifest.use_monitoring`에서 관리한다. 초기 배포 후 DB가 준비되면 `python3 ../../scripts/setup-mysql-exporters.py --kubeconfig <경로>`로 ops exporter Secret을 준비한다. DB 암호 변경 시에도 재실행하고 해당 exporter를 재시작한다. 비밀 값은 출력하거나 Git/Terraform에 기록하지 않는다.
- MySQL exporter는 `metrics_exporter` 전용 계정으로 global status/variables와 활성 InnoDB 트랜잭션 수·최장 시간을 수집한다. COMMIT/ROLLBACK 명령률은 자동 커밋 포함 전체 TPS가 아니며, Hikari active는 사용 중 커넥션 수다. Deadlock 상세 SQL은 수집하지 않는다.
- 오류나 OOM이 한 번도 없거나 락 대기가 없는 경우 해당 시계열/평균 대기시간이 비어 있을 수 있다. 수집 상태 패널의 up/mysql_up을 함께 확인한다.
- exporter와 USE Prometheus의 추가 CPU 예약량은 합계 500m(노드 exporter 4개 포함)이다. 팀 노드에는 node-exporter 50m씩 추가되므로 이후 성능 비교는 동일한 모니터링 조건에서 수행한다.


### 팀별 공개 대시보드와 활성 트랜잭션

- A: `https://1.201.114.63:8082/grafana/d/challenge-team-a`
- B: `https://1.201.114.63:8082/grafana/d/challenge-team-b`
- C: `https://1.201.114.63:8082/grafana/d/challenge-team-c`
- 익명 Viewer 유지. 각 대시보드는 팀·네임스페이스를 고정하고 노드는 `challenge-worker` 라벨로 찾는다. 접근 통제는 아니며 다른 팀 URL도 열 수 있다.
- 팀 화면에는 기존 API/주문/k6 지표와 USE 자원 지표를 함께 제공한다. 해당 팀 payment 컨테이너는 포함하지만 공유 운영 워커 전체 사용량은 팀 워커 지표에 섞지 않는다.
- `metrics_exporter` 전용 MySQL 계정: `PROCESS ON *.*`, 최대 연결 3개. 앱 데이터 SELECT/UPDATE 권한과 GRANT 권한 없음. 자격 증명은 `ops/mysql-exporter-a,b,c` Secret으로만 전달.
- 활성 InnoDB 트랜잭션 수·최장 경과 시간은 `info_schema.innodb_trx` collector로 15초마다 수집. 짧은 트랜잭션은 샘플 사이에 종료될 수 있으며 TPS 또는 Hikari active와 다르다.
- 새 DB 구축 시 `python3 ../../scripts/grant-mysql-monitoring.py --kubeconfig "$KUBECONFIG"`로 전용 계정을 생성할 수 있다. 일회성 init-file로 권한을 부여하고 제거하기 때문에 DB별로 두 번 재시작한다. 부하 테스트 중 실행하지 않는다. 기존 DB 데이터와 root 비밀번호는 변경하지 않는다.
- 전용 계정 비밀번호를 바꾸면 exporter 재시작 후 `mysql_up`, collector 로그, 트랜잭션 지표를 확인한다. 기존 `setup-mysql-exporters.py`는 전용 계정 Secret을 덮어쓰지 않는다.
