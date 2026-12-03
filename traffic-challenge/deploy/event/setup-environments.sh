#!/usr/bin/env bash
# Run with repository admin permissions and the event operator's kubeconfig.
set -euo pipefail
cd "$(dirname "$0")"
: "${KUBECONFIG:?Specify the event cluster kubeconfig}"
repo=$(gh repo view --json nameWithOwner --jq '.nameWithOwner')
for team in team-a team-b team-c; do
  endpoint="repos/$repo/environments/$team"
  if ! gh api "$endpoint" --silent 2>/dev/null; then
    printf '%s' '{"deployment_branch_policy":{"protected_branches":false,"custom_branch_policies":true}}' |
      gh api -X PUT "$endpoint" --input - --silent
  fi
  gh api "$endpoint" | jq -e '.deployment_branch_policy.custom_branch_policies == true' >/dev/null
  branch="week08/$team"
  policies=$(gh api --paginate "$endpoint/deployment-branch-policies" --jq '.branch_policies[] | [.type,.name] | @tsv')
  if [[ -z "$policies" ]]; then
    gh api -X POST "$endpoint/deployment-branch-policies" -f name="$branch" -f type=branch --silent
  elif [[ "$policies" != "$(printf 'branch\t%s' "$branch")" ]]; then
    echo "$team has a different branch policy. Review it before issuing credentials." >&2
    exit 1
  fi
  ./team-credential.sh "$team" | gh secret set TEAM_KUBECONFIG --repo "$repo" --env "$team"
done
