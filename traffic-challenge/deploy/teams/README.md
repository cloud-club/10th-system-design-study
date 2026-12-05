# 참가자용 Kubernetes 설정

각 팀 폴더의 YAML은 2026-12-05 클러스터에서 가져온 기준 설정입니다. 자동 적용은 이 파일 내용을 기준으로 리소스를 맞추므로, 이후 변경한 설정도 반드시 파일에 반영하세요.
자신의 `week08/team-a`, `week08/team-b`, `week08/team-c` 브랜치에서 자기 팀 폴더를 수정하세요.

## 어떤 파일을 수정하나요?

| 파일 | 수정하는 설정 |
|---|---|
| `team-a/be.yaml` | BE 복제본 수, CPU·메모리, Tomcat 스레드, Hikari 연결 수, 상태 확인 |
| `team-a/fe.yaml` | FE 복제본 수, CPU·메모리, 상태 확인 |
| `team-a/db.yaml` | MySQL CPU·메모리, 실행 옵션 등 |
| `team-a/*-service.yaml` | FE·BE·DB 내부 통신 설정 |

B·C팀은 자신의 팀 폴더를 사용합니다. 공통 모듈 경로의 `team-a`와 달리 이 폴더는 실제 팀별 파일입니다.
초기 BE는 CPU request/limit 1코어, Tomcat 최대 50, Hikari 최대 10입니다.
DB는 CPU request 1코어이며 CPU limit은 없습니다. 변경 가능한 범위는 행사 규칙을 따릅니다.

## 자동 적용 — 팀 브랜치에 머지

자기 팀 폴더의 YAML을 수정하고 `week08/team-a`, `week08/team-b`, `week08/team-c` 중 자기 팀 브랜치에 머지하세요.
Actions가 팀 YAML 검증 → FE·BE 테스트/이미지 빌드 → 전체 서버 dry-run → 자기 팀 YAML 적용 → rollout 확인 순서로 진행합니다. YAML 변경만 있어도 현재 파이프라인은 FE·BE 이미지를 함께 빌드합니다.

지원 리소스: Deployment, StatefulSet, ClusterIP Service, ConfigMap, PVC, HPA(v2), PDB, Job, CronJob.
Secret/RBAC/Node/Namespace/NetworkPolicy 등 운영진 관리 대상은 자동 적용하지 않습니다. 새 파일도 자신의 팀 폴더에 넣으세요. 파일 삭제만으로 클러스터 자원을 삭제하지 않으며, 삭제가 필요하면 운영진에 요청하세요.

참가자는 워크플로, `ci-apply.py`, 다른 팀 폴더를 수정하면 안 됩니다. GitHub 관리자 보호를 설정할 권한이 없어 이 규칙은 운영진이 변경 이력으로 확인합니다. 검증 스크립트만으로 악의적인 워크플로 변경을 차단할 수는 없습니다.

## 운영진 수동 적용 — A팀 예시

저장소 루트에서 실행합니다. B·C팀은 경로와 팀 이름을 바꾸세요.

```bash
export KUBECONFIG="/실제경로/team-a.yaml"
kubectl config current-context
kubectl -n team-a get pods

# 1. deploy/teams/team-a/be.yaml의 원하는 값을 수정합니다.
# 2. 서버 검증만 수행합니다. 실제 설정은 변경하지 않습니다.
bash traffic-challenge/deploy/teams/apply.sh team-a be --dry-run

# 3. 실제 적용하고 교체 완료를 기다립니다.
bash traffic-challenge/deploy/teams/apply.sh team-a be

# 4. 상태와 로그를 확인합니다.
kubectl -n team-a get pods
kubectl -n team-a logs deployment/be --tail=100
```

FE는 `be` 대신 `fe`, DB는 `db`, Service 설정은 `services`를 지정합니다.
수정한 대상만 적용하세요. 변경한 YAML은 팀 브랜치에 커밋해 제출합니다.

## 코드 배포와 설정 적용은 다릅니다

- **FE·BE 코드:** 팀 브랜치 머지 → 기존 CI/CD가 이미지 빌드·게시·배포.
- **이 폴더의 YAML:** 자기 팀 브랜치에 머지하면 해당 팀 폴더가 자동 적용됩니다. 직접 적용 명령은 운영진 점검용입니다.
- **이미지 보존:** `apply.sh`는 실행 직전 클러스터의 현재 이미지 주소를 읽어 적용합니다. YAML의 초기 이미지 주소 때문에 CI가 배포한 버전이 되돌아가지 않습니다.
- **동시 작업 금지:** CI 배포와 설정 적용을 동시에 실행하지 마세요. 조회와 적용 사이에 새 배포가 완료되면 이미지 버전이 경합할 수 있습니다.
- **HPA 사용 시:** Deployment YAML의 `spec.replicas`를 제거한 뒤 적용하세요. 고정 복제본 수로 HPA 결과를 덮어쓰지 않도록 합니다.
- **새 자원:** 지원 리소스의 YAML을 자기 팀 폴더에 추가하고 머지하세요. 모든 파일에 자기 팀 namespace를 명시해야 합니다.

## 유지해야 할 연결

- namespace, 기존 Deployment/Service 이름, selector와 포트는 클라이언트·CI·모니터링 연결에 사용됩니다.
- `nodeSelector`와 `tolerations`는 팀 전용 워커 배치 설정입니다. 다른 팀이나 운영 워커로 변경하지 마세요.
- 외부 결제 주소 `PAYMENT_BASE_URL`과 외부 결제 서비스는 행사 고정 조건입니다.
- DB는 기존 PVC `db-data`를 참조합니다. 이 폴더는 PVC를 생성·삭제하거나 데이터를 초기화하지 않습니다.
- MySQL은 단일 인스턴스와 기존 PVC를 사용합니다. 복제 설정 없이 replicas만 늘리면 안 됩니다. DB 설정 변경은 재시작과 중단을 유발할 수 있습니다.
- 기존 `store-db`, `gabia-pull` Secret을 이름으로 참조합니다. 비밀번호·인증서·kubeconfig는 Git에 넣지 마세요.
- YAML의 `image`는 기준 시점 스냅샷입니다. 기존 서비스 설정 적용에는 `apply.sh`를 사용하세요.

운영진은 행사 도중 팀 설정을 Terraform으로 다시 적용하지 않아야 합니다. 초기 Terraform과 참가자 YAML은 같은 리소스를 다루므로 재적용하면 팀의 변경을 덮어쓸 수 있습니다.
