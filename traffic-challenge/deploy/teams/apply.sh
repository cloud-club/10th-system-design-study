#!/usr/bin/env bash
# Apply one team's settings while keeping its currently deployed image.
set -euo pipefail
if [[ $# -lt 2 || $# -gt 3 ]]; then
  echo 'Usage: bash apply.sh team-a|team-b|team-c fe|be|db|services [--dry-run]' >&2
  exit 2
fi
team="$1"
app="$2"
case "$team" in team-a|team-b|team-c) ;; *) echo 'Invalid team' >&2; exit 2;; esac
case "$app" in fe|be|db|services) ;; *) echo 'Invalid resource' >&2; exit 2;; esac
flags=()
if [[ $# -eq 3 ]]; then
  [[ "$3" == '--dry-run' ]] || { echo 'Unknown option' >&2; exit 2; }
  flags+=(--dry-run=server)
fi
: "${KUBECONFIG:?Set KUBECONFIG to your team credential file first}"
root="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
if [[ "$app" == services ]]; then
  kubectl -n "$team" apply "${flags[@]}" \
    -f "$root/$team/fe-service.yaml" \
    -f "$root/$team/be-service.yaml" \
    -f "$root/$team/db-service.yaml"
  exit 0
fi
# Never reapply the snapshot's old image after a newer CI deployment.
image="$(kubectl -n "$team" get deployment "$app" -o "jsonpath={.spec.template.spec.containers[?(@.name=='$app')].image}")"
[[ -n "$image" ]] || { echo 'Live image not found; nothing applied' >&2; exit 1; }
file="$(mktemp)"
trap 'rm -f "$file"' EXIT
patch="$(printf '{"spec":{"template":{"spec":{"containers":[{"name":"%s","image":"%s"}]}}}}' "$app" "$image")"
kubectl -n "$team" patch --local --type=strategic -f "$root/$team/$app.yaml" -p "$patch" -o yaml > "$file"
kubectl -n "$team" apply "${flags[@]}" -f "$file"
if [[ ${#flags[@]} -eq 0 ]]; then
  kubectl -n "$team" rollout status "deployment/$app" --timeout=5m
fi
