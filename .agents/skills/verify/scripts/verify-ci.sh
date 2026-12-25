#!/usr/bin/env bash
set -euo pipefail

REPO="valentinyeo/postbox-android"
sha=""
out=""

while [ "$#" -gt 0 ]; do
  case "$1" in
    --out)
      if [ "$#" -lt 2 ]; then
        echo "verify-ci: --out needs a directory" >&2
        exit 2
      fi
      out="$2"
      shift 2
      ;;
    -h|--help)
      echo "usage: verify-ci.sh [<commit-sha>] [--out <dir>]"
      exit 0
      ;;
    *)
      if [ -n "$sha" ]; then
        echo "verify-ci: unexpected argument $1" >&2
        exit 2
      fi
      sha="$1"
      shift
      ;;
  esac
done

sha="${sha:-$(git rev-parse HEAD)}"
if [ -z "$out" ]; then
  out="$(mktemp -d)"
fi
mkdir -p "$out"

check_runs="$(gh api "repos/${REPO}/commits/${sha}/check-runs?per_page=30")"
if ! printf '%s' "$check_runs" | jq -e '(.check_runs | length) > 0 and all(.check_runs[]; .status == "completed" and .conclusion == "success")' >/dev/null; then
  echo "verify-ci: check runs for ${sha} are not all green" >&2
  printf '%s' "$check_runs" | jq -r '.check_runs[] | "\(.name): status=\(.status) conclusion=\(.conclusion)"' >&2
  exit 1
fi

run_id="$(gh api "repos/${REPO}/actions/runs?head_sha=${sha}&per_page=5" --jq '[.workflow_runs[] | select(.name == "CI" and .status == "completed" and .conclusion == "success")][0].id // empty')"
if [ -z "$run_id" ]; then
  echo "verify-ci: no successful CI run for ${sha}" >&2
  exit 1
fi

gh run download -R "$REPO" "$run_id" \
  -n postbox-android-debug-apk \
  -n postbox-android-test-reports \
  -n postbox-ffi-android \
  -D "$out"

require_nonempty() {
  local label="$1"
  shift
  local found
  found="$(find "$out" "$@" -type f -size +0c -print -quit)"
  if [ -z "$found" ]; then
    echo "verify-ci: missing or empty ${label}" >&2
    exit 1
  fi
}

require_nonempty "app-debug.apk" -name app-debug.apk
require_nonempty "jniLibs/arm64-v8a/libpostbox_ffi.so" -path '*jniLibs/arm64-v8a/libpostbox_ffi.so'
require_nonempty "jniLibs/x86_64/libpostbox_ffi.so" -path '*jniLibs/x86_64/libpostbox_ffi.so'
require_nonempty "kotlin/dev/postbox/android/ffi/postbox_ffi.kt" -path '*kotlin/dev/postbox/android/ffi/postbox_ffi.kt'

xml_count=0
while IFS= read -r -d '' xml; do
  xml_count=$((xml_count + 1))
  if ! python3 -c '
import sys, xml.etree.ElementTree as ET
root = ET.parse(sys.argv[1]).getroot()
suites = [root] if root.tag == "testsuite" else root.findall(".//testsuite")
tests = sum(int(s.get("tests", "0")) for s in suites)
failures = sum(int(s.get("failures", "0")) for s in suites)
errors = sum(int(s.get("errors", "0")) for s in suites)
sys.exit(0 if tests > 0 and failures == 0 and errors == 0 else 1)
' "$xml"; then
    echo "verify-ci: failing or empty JUnit report ${xml}" >&2
    exit 1
  fi
done < <(find "$out" -name 'TEST-*.xml' -type f -print0)
if [ "$xml_count" -eq 0 ]; then
  echo "verify-ci: no TEST-*.xml reports found" >&2
  exit 1
fi

txt_count=0
while IFS= read -r -d '' txt; do
  txt_count=$((txt_count + 1))
  if grep -qv '^PASS' "$txt" || ! grep -q '^PASS' "$txt"; then
    echo "verify-ci: report ${txt} contains non-PASS or no PASS lines" >&2
    cat "$txt" >&2
    exit 1
  fi
done < <(find "$out" -path '*/reports/postbox-m1/*.txt' -type f -print0)
if [ "$txt_count" -eq 0 ]; then
  echo "verify-ci: no reports/postbox-m1/*.txt notes found" >&2
  exit 1
fi

for png in \
  hub-connect-insecure-url.png \
  unified-inbox-zincdark.png \
  unified-inbox-amoled.png \
  unified-inbox-light.png \
  accounts-sheet.png \
  inbox-unread-only.png \
  inbox-swipe-archive.png \
  inbox-undo-snackbar.png \
  chat-actions-sheet.png \
  workspace-hibernate-sheet.png \
  hibernated-wake-now.png \
  search-fts-results.png \
  chat-thread-whatsapp.png \
  chat-thread-slack.png \
  slack-thread-sheet.png \
  message-actions-sheet.png \
  chat-media-grid.png \
  media-lightbox.png \
  chat-voice-note.png \
  chat-telegram-media-error.png \
  settings-update-and-sync.png
do
  require_nonempty "reports/postbox-m1/${png}" -path "*/reports/postbox-m1/${png}"
done

echo "VERIFY_OK sha=${sha} run=${run_id} out=${out}"
