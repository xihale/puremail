#!/usr/bin/env bash
# Audits or idempotently configures GitHub Actions workflows and the main branch
# CI Gate ruleset from .github/rulesets/main-ci-gate.json via the gh CLI.
# Usage: tools/configure-github-ci.sh [--check|--apply] [--workflows-only] [--repo OWNER/REPO]
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
ruleset_file="$root/.github/rulesets/main-ci-gate.json"
required_workflows=(
  ".github/workflows/test.yml"
  ".github/workflows/security.yml"
  ".github/workflows/plumber.yml"
)

mode=""
repo=""
workflows_only=false

usage() {
  cat <<'EOF'
Usage: tools/configure-github-ci.sh [--check|--apply] [--workflows-only] [--repo OWNER/REPO]

Audits (default) or idempotently configures GitHub Actions workflows and the
main branch CI Gate ruleset using .github/rulesets/main-ci-gate.json.

Options:
  --check             Read-only audit of workflows and the main ruleset (default)
  --apply             Enable disabled workflows, upsert the ruleset, then verify
  --workflows-only    With --check, audit workflow activation only and skip ruleset checks
  --repo OWNER/REPO   Target GitHub repository (defaults to current gh repo)
  -h, --help          Show this help message

Requirements:
  - Authenticated gh CLI session (gh auth status) and jq
  - --check uses read-only GitHub API calls (actions: read, administration: read)
  - --check --workflows-only requires only actions: read (skips ruleset endpoint)
  - --apply requires repository admin privileges (actions: write, administration: write)
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --check)
      if [[ -n "$mode" && "$mode" != "check" ]]; then
        echo "ERROR: Cannot combine --check and --apply" >&2
        exit 1
      fi
      mode="check"
      shift
      ;;
    --apply)
      if [[ -n "$mode" && "$mode" != "apply" ]]; then
        echo "ERROR: Cannot combine --check and --apply" >&2
        exit 1
      fi
      mode="apply"
      shift
      ;;
    --workflows-only)
      workflows_only=true
      shift
      ;;
    --repo)
      if [[ $# -lt 2 || -z "${2:-}" ]]; then
        echo "ERROR: --repo requires an OWNER/REPO argument" >&2
        exit 1
      fi
      repo="$2"
      shift 2
      ;;
    --repo=*)
      repo="${1#*=}"
      if [[ -z "$repo" ]]; then
        echo "ERROR: --repo requires an OWNER/REPO argument" >&2
        exit 1
      fi
      shift
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "Unknown argument: $1" >&2
      usage >&2
      exit 1
      ;;
  esac
done

mode="${mode:-check}"

if [[ "$mode" == "apply" && "$workflows_only" == "true" ]]; then
  echo "ERROR: Cannot combine --apply and --workflows-only" >&2
  exit 1
fi

for bin in gh jq; do
  if ! command -v "$bin" >/dev/null 2>&1; then
    echo "ERROR: Required command '$bin' not found in PATH" >&2
    exit 1
  fi
done

if [[ "$workflows_only" != "true" ]]; then
  if [[ ! -f "$ruleset_file" ]]; then
    echo "ERROR: Ruleset file not found: $ruleset_file" >&2
    exit 1
  fi

  if ! jq empty "$ruleset_file" >/dev/null 2>&1; then
    echo "ERROR: Invalid JSON in $ruleset_file" >&2
    exit 1
  fi
fi

if [[ -z "$repo" ]]; then
  if ! repo="$(gh repo view --json nameWithOwner --jq .nameWithOwner 2>/dev/null)" || [[ -z "$repo" ]]; then
    echo "ERROR: Could not determine repository from current gh context. Pass --repo OWNER/REPO." >&2
    exit 1
  fi
fi

if [[ ! "$repo" =~ ^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$ ]]; then
  echo "ERROR: Invalid repository format '$repo' (expected OWNER/REPO)" >&2
  exit 1
fi

gh_api_get() {
  local endpoint="$1"
  gh api \
    -H "Accept: application/vnd.github+json" \
    -H "X-GitHub-Api-Version: 2022-11-28" \
    "$endpoint"
}

gh_api_get_paginated() {
  local endpoint="$1"
  gh api --paginate \
    -H "Accept: application/vnd.github+json" \
    -H "X-GitHub-Api-Version: 2022-11-28" \
    "$endpoint"
}

fetch_workflows_json() {
  local raw
  if ! raw="$(gh_api_get_paginated "repos/${repo}/actions/workflows")"; then
    echo "ERROR: Failed to list GitHub Actions workflows for ${repo}. Check 'gh auth status' and actions permissions." >&2
    return 1
  fi
  jq -s '[.[].workflows[]?]' <<<"$raw"
}

fetch_rulesets_json() {
  local raw
  if ! raw="$(gh_api_get_paginated "repos/${repo}/rulesets")"; then
    echo "ERROR: Failed to list repository rulesets for ${repo}. Check 'gh auth status' and repository administration permissions." >&2
    return 1
  fi
  jq -s 'add // []' <<<"$raw"
}

ruleset_name=""
expected_checks_json=""
if [[ "$workflows_only" != "true" ]]; then
  ruleset_name="$(jq -r '.name' "$ruleset_file")"
  expected_checks_json="$(jq -c '
    (.rules[] | select(.type == "required_status_checks") | .parameters.required_status_checks)
    | sort_by(.context)
  ' "$ruleset_file")"
fi

apply_config() {
  echo "==> Applying GitHub CI configuration for ${repo}..."

  local workflows_json
  workflows_json="$(fetch_workflows_json)"

  local wf_path wf_info wf_id wf_name wf_state
  for wf_path in "${required_workflows[@]}"; do
    wf_info="$(jq -c --arg p "$wf_path" 'first(.[] | select(.path == $p)) // empty' <<<"$workflows_json")"
    if [[ -z "$wf_info" ]]; then
      echo "ERROR: Workflow not found on GitHub Actions: ${wf_path}" >&2
      return 1
    fi
    wf_id="$(jq -r '.id' <<<"$wf_info")"
    wf_name="$(jq -r '.name' <<<"$wf_info")"
    wf_state="$(jq -r '.state' <<<"$wf_info")"
    if [[ "$wf_state" == "active" ]]; then
      echo "    Workflow already active: ${wf_name} (${wf_path}, id=${wf_id})"
    else
      echo "    Enabling workflow: ${wf_name} (${wf_path}, id=${wf_id}, was=${wf_state})"
      gh api -X PUT \
        -H "Accept: application/vnd.github+json" \
        -H "X-GitHub-Api-Version: 2022-11-28" \
        "repos/${repo}/actions/workflows/${wf_id}/enable" >/dev/null
    fi
  done

  local rulesets_json existing_id
  rulesets_json="$(fetch_rulesets_json)"
  existing_id="$(jq -r --arg name "$ruleset_name" 'first(.[] | select(.name == $name and .target == "branch") | .id) // empty' <<<"$rulesets_json")"

  if [[ -n "$existing_id" ]]; then
    echo "    Updating existing ruleset '${ruleset_name}' (id=${existing_id}) from ${ruleset_file#$root/}"
    gh api -X PUT \
      -H "Accept: application/vnd.github+json" \
      -H "X-GitHub-Api-Version: 2022-11-28" \
      "repos/${repo}/rulesets/${existing_id}" \
      --input "$ruleset_file" >/dev/null
  else
    echo "    Creating ruleset '${ruleset_name}' from ${ruleset_file#$root/}"
    gh api -X POST \
      -H "Accept: application/vnd.github+json" \
      -H "X-GitHub-Api-Version: 2022-11-28" \
      "repos/${repo}/rulesets" \
      --input "$ruleset_file" >/dev/null
  fi
}

check_config() {
  echo "==> Checking GitHub CI governance for ${repo} (read-only)..."
  local failures=0

  local workflows_json
  workflows_json="$(fetch_workflows_json)"

  local wf_path wf_info wf_name wf_state
  for wf_path in "${required_workflows[@]}"; do
    wf_info="$(jq -c --arg p "$wf_path" 'first(.[] | select(.path == $p)) // empty' <<<"$workflows_json")"
    if [[ -z "$wf_info" ]]; then
      echo "[FAIL] Workflow missing from GitHub Actions: ${wf_path}" >&2
      failures=$((failures + 1))
      continue
    fi
    wf_name="$(jq -r '.name' <<<"$wf_info")"
    wf_state="$(jq -r '.state' <<<"$wf_info")"
    if [[ "$wf_state" == "active" ]]; then
      echo "[PASS] Workflow active: ${wf_name} (${wf_path})"
    else
      echo "[FAIL] Workflow not active: ${wf_name} (${wf_path}) has state '${wf_state}' (expected 'active')" >&2
      failures=$((failures + 1))
    fi
  done

  if [[ "$workflows_only" == "true" ]]; then
    echo "[WARN] Skipping branch ruleset audit (--workflows-only). Ruleset checks require a read-only token with 'administration: read' (e.g. CI_GOVERNANCE_READ_TOKEN)." >&2
  else
    local rulesets_json ruleset_id ruleset_detail
    rulesets_json="$(fetch_rulesets_json)"
    ruleset_id="$(jq -r --arg name "$ruleset_name" 'first(.[] | select(.name == $name and .target == "branch") | .id) // empty' <<<"$rulesets_json")"

    if [[ -z "$ruleset_id" ]]; then
      echo "[FAIL] Branch ruleset '${ruleset_name}' not found on ${repo}" >&2
      failures=$((failures + 1))
    else
      if ! ruleset_detail="$(gh_api_get "repos/${repo}/rulesets/${ruleset_id}")"; then
        echo "[FAIL] Failed to fetch details for ruleset '${ruleset_name}' (id=${ruleset_id})" >&2
        failures=$((failures + 1))
      else
        local enforcement targets_default has_deletion has_non_ff actual_checks_json
        enforcement="$(jq -r '.enforcement // ""' <<<"$ruleset_detail")"
        if [[ "$enforcement" == "active" ]]; then
          echo "[PASS] Ruleset '${ruleset_name}' (id=${ruleset_id}) enforcement is active"
        else
          echo "[FAIL] Ruleset '${ruleset_name}' enforcement is '${enforcement}' (expected 'active')" >&2
          failures=$((failures + 1))
        fi

        targets_default="$(jq -r '
          ((.conditions.ref_name.include // []) | any(. == "~DEFAULT_BRANCH" or . == "refs/heads/main"))
          and (((.conditions.ref_name.exclude // []) | any(. == "~DEFAULT_BRANCH" or . == "refs/heads/main")) | not)
        ' <<<"$ruleset_detail")"
        if [[ "$targets_default" == "true" ]]; then
          echo "[PASS] Ruleset '${ruleset_name}' targets default branch (~DEFAULT_BRANCH / main)"
        else
          echo "[FAIL] Ruleset '${ruleset_name}' does not target ~DEFAULT_BRANCH (main)" >&2
          failures=$((failures + 1))
        fi

        has_deletion="$(jq -r '(.rules // []) | any(.type == "deletion")' <<<"$ruleset_detail")"
        if [[ "$has_deletion" == "true" ]]; then
          echo "[PASS] Ruleset '${ruleset_name}' blocks branch deletion"
        else
          echo "[FAIL] Ruleset '${ruleset_name}' is missing the 'deletion' rule" >&2
          failures=$((failures + 1))
        fi

        has_non_ff="$(jq -r '(.rules // []) | any(.type == "non_fast_forward")' <<<"$ruleset_detail")"
        if [[ "$has_non_ff" == "true" ]]; then
          echo "[PASS] Ruleset '${ruleset_name}' blocks force pushes (non_fast_forward)"
        else
          echo "[FAIL] Ruleset '${ruleset_name}' is missing the 'non_fast_forward' rule" >&2
          failures=$((failures + 1))
        fi

        actual_checks_json="$(jq -c '
          [(.rules // [])[] | select(.type == "required_status_checks") | .parameters.required_status_checks[]? | {context, integration_id}]
          | sort_by(.context)
        ' <<<"$ruleset_detail")"
        if [[ "$actual_checks_json" == "$expected_checks_json" ]]; then
          echo "[PASS] Ruleset '${ruleset_name}' requires exact status checks: ${actual_checks_json}"
        else
          echo "[FAIL] Ruleset '${ruleset_name}' required status checks mismatch: got ${actual_checks_json}, expected ${expected_checks_json}" >&2
          failures=$((failures + 1))
        fi
      fi
    fi
  fi

  if [[ "$failures" -ne 0 ]]; then
    echo "==> Verification FAILED (${failures} issue(s) found). Run './tools/configure-github-ci.sh --apply --repo ${repo}' with admin privileges to remediate." >&2
    return 1
  fi

  if [[ "$workflows_only" == "true" ]]; then
    echo "==> Verification PASSED (workflows-only): all required workflows are active (branch ruleset check skipped)."
  else
    echo "==> Verification PASSED: all required workflows are active and ruleset '${ruleset_name}' matches ${ruleset_file#$root/}."
  fi
}

if [[ "$mode" == "apply" ]]; then
  apply_config
fi

check_config
