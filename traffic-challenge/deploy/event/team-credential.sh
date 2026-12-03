#!/usr/bin/env bash
# Writes a bounded, namespace-scoped kubeconfig to stdout for gh secret set.
set -euo pipefail
team=${1:?Specify team-a, team-b or team-c}
case "$team" in team-a|team-b|team-c) ;; *) exit 2 ;; esac
: "${KUBECONFIG:?Specify the event cluster kubeconfig}"
kubectl -n "$team" create token store-deployer --duration=8h |
  jq -R --arg team "$team" \
    --arg server "$(kubectl config view --minify -o jsonpath='{.clusters[0].cluster.server}')" \
    --arg ca "$(kubectl config view --minify --flatten --raw -o jsonpath='{.clusters[0].cluster.certificate-authority-data}')" \
    '{apiVersion:"v1",kind:"Config",clusters:[{name:"event",cluster:{server:$server,"certificate-authority-data":$ca}}],
      contexts:[{name:$team,context:{cluster:"event",namespace:$team,user:$team}}],
      "current-context":$team,users:[{name:$team,user:{token:.}}]}'
