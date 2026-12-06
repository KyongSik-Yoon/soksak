#!/usr/bin/env bash
# Wait for the Android CI job of a commit and report the result.
#   scripts/ci-wait.sh            # current HEAD
#   scripts/ci-wait.sh <sha>      # a specific commit
# Prints the run, the job status every 30s, then on success the build release APK link,
# on failure the Kotlin compiler errors / failed tests from the job log.
# Auth: the gh CLI login (gh api), so no token is handled here.
set -euo pipefail

REPO="KyongSik-Yoon/soksak"
SHA=$(git rev-parse "${1:-HEAD}")  # the runs API matches only the full SHA

api() { gh api "repos/$REPO/$1"; }
py() { python3 -c "$1"; }

echo "Waiting for CI on ${SHA:0:7}…"
RUN=""
for _ in $(seq 1 40); do
  RUN=$(api "actions/runs?head_sha=$SHA&per_page=20" | py '
import sys, json
runs = [r for r in json.load(sys.stdin).get("workflow_runs", []) if r["name"] == "CI"]
print("%s %s" % (runs[0]["id"], runs[0]["run_number"]) if runs else "")')
  [ -n "$RUN" ] && break
  sleep 10
done
[ -z "$RUN" ] && { echo "No CI run found for $SHA"; exit 1; }
RUN_ID=${RUN%% *}; RUN_NO=${RUN##* }
echo "Run #$RUN_NO  https://github.com/$REPO/actions/runs/$RUN_ID"

while true; do
  read -r STATUS CONCL JOB_ID < <(api "actions/runs/$RUN_ID/jobs" | py '
import sys, json
j = [x for x in json.load(sys.stdin).get("jobs", []) if x["name"].startswith("Android")]
print("%s %s %s" % (j[0]["status"], j[0]["conclusion"], j[0]["id"]) if j else "queued None 0")')
  echo "$(date +%T) android: $STATUS/$CONCL"
  [ "$STATUS" = "completed" ] && break
  sleep 30
done

if [ "$CONCL" = "success" ]; then
  api "releases/tags/build-$RUN_NO" | py '
import sys, json
r = json.load(sys.stdin)
for a in r.get("assets", []):
    name = a.get("name", "")
    url = a["browser_download_url"]
    if name.endswith(".apk"):
        print("APK:", url)
    elif name.endswith(".json") or name.endswith(".dex.gz"):
        print("PATCH:", url)
    else:
        print("ASSET:", url)' || true
  echo "Phone: open Soksak → Update (or Settings → Updates → Check)."
  exit 0
fi

# Android 잡이 선행 잡(sherpa-qnn 등) 실패로 skipped 된 경우 실제 실패한 잡의 로그를 출력한다.
FAILED_JOBS=$(api "actions/runs/$RUN_ID/jobs" | py '
import sys, json
jobs = json.load(sys.stdin).get("jobs", [])
failed = [x for x in jobs if x.get("conclusion") in ("failure", "timed_out")]
if not failed:
    failed = [x for x in jobs if x.get("conclusion") not in ("success", "skipped", None)]
for x in failed:
    print("%s\t%s\t%s" % (x["id"], x.get("conclusion", ""), x.get("name", "")))')

if [ -z "$FAILED_JOBS" ] && [ "$JOB_ID" != "0" ]; then
  FAILED_JOBS="${JOB_ID}	${CONCL}	Android"
fi

TMP_LOG=$(mktemp)
trap 'rm -f "$TMP_LOG"' EXIT

while IFS=$'\t' read -r FAIL_ID FAIL_CONCL FAIL_NAME; do
  [ -z "$FAIL_ID" ] && continue
  echo "---- failure excerpt: ${FAIL_NAME} (${FAIL_CONCL}, job ${FAIL_ID}) ----"
  gh api "repos/$REPO/actions/jobs/$FAIL_ID/logs" 2>/dev/null \
    | sed 's/^[0-9TZ:.-]* //' > "$TMP_LOG" || true
  if grep -aEq "^e: |error:|fatal:|FAILED|Test.*>.*FAILED|AssertionError|Expected|What went wrong|^missing( symbol)?:" "$TMP_LOG"; then
    grep -aE "^e: |error:|fatal:|FAILED|Test.*>.*FAILED|AssertionError|Expected|What went wrong|^missing( symbol)?:" "$TMP_LOG" | head -60 || true
  else
    tail -60 "$TMP_LOG"
  fi
done <<< "$FAILED_JOBS"
exit 1
