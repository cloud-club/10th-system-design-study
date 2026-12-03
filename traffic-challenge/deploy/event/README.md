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
