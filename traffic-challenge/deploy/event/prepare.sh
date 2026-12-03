#!/usr/bin/env bash
# Prepare namespaces, rollout identities and pull/database secrets before starting pods.
set -euo pipefail
cd "$(dirname "$0")"
: "${TF_VAR_kubeconfig_path:?}" "${TF_VAR_registry_host:?}"
export KUBECONFIG="$TF_VAR_kubeconfig_path"
# Namespace and RBAC targets do not consume an image.
export TF_VAR_image_tag="${TF_VAR_image_tag:-0000000000000000000000000000000000000000}"
teams=(team-a team-b team-c)
targets=(-target=kubernetes_namespace_v1.ops )
for role in "${teams[@]}" ops; do
  kubectl get nodes -l "challenge-worker=$role" -o json |
    jq -e '.items | length == 1 and all(.[]; any(.status.conditions[]; .type == "Ready" and .status == "True"))' >/dev/null
done
for team in "${teams[@]}"; do
  targets+=("-target=module.store[\"$team\"].kubernetes_namespace_v1.space")
done
prepare_resources() {
  local plan
  plan=$(mktemp)
  # Check that Terraform did not widen the target graph to workloads or storage.
  terraform plan -input=false -out="$plan" "$@" >/dev/null
  terraform show -json "$plan" | jq -e 'all(.resource_changes[]?;
    .change.actions == ["no-op"] or
    (.change.actions == ["create"] and
     (.type | IN("kubernetes_namespace_v1","kubernetes_role_v1","kubernetes_role_binding_v1","kubernetes_service_account_v1"))))' >/dev/null
  terraform apply -input=false "$plan"
  rm -f "$plan"
}
prepare_resources "${targets[@]}"
prepare_resources -target=kubernetes_role_binding_v1.cd
# Extract only this registry's credentials. Keep credential material in pipes.
registry_auth() {
  local config="${DOCKER_CONFIG:-$HOME/.docker}/config.json" helper
  helper=$(jq -r --arg host "$TF_VAR_registry_host" '.credHelpers[$host] // .credsStore // empty' "$config")
  if [[ -n "$helper" ]]; then
    printf '%s\n' "$TF_VAR_registry_host" | "docker-credential-$helper" get |
      jq -ce --arg host "$TF_VAR_registry_host" '{auths:{($host):{auth:((.Username+":"+.Secret)|@base64)}}}'
  else
    jq -ce --arg host "$TF_VAR_registry_host" '.auths[$host] | select(.auth) | {auths:{($host):.}}' "$config"
  fi
}
for ns in ops team-a team-b team-c team-a-payment team-b-payment team-c-payment; do
  registry_auth | kubectl -n "$ns" create secret generic gabia-pull --type=kubernetes.io/dockerconfigjson \
    --from-file=.dockerconfigjson=/dev/stdin --dry-run=client -o yaml |
    kubectl apply --server-side --field-manager=challenge-bootstrap -f - >/dev/null
done
for team in "${teams[@]}"; do
  if [[ -z "$(kubectl -n "$team" get secret store-db --ignore-not-found -o name)" ]]; then
    openssl rand -hex 32 | tr -d '\n' | kubectl -n "$team" create secret generic store-db --from-file=password=/dev/stdin
  fi
done
