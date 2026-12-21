#!/usr/bin/env bash
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
tla_version="1.7.4"
tla_sha256="936a262061c914694dfd669a543be24573c45d5aa0ff20a8b96b23d01e050e88"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
jar="${TLA2TOOLS_JAR:-$work/tla2tools.jar}"

if [ ! -f "$jar" ]; then
  curl -sSfL -o "$jar" "https://github.com/tlaplus/tlaplus/releases/download/v${tla_version}/tla2tools.jar"
fi
echo "${tla_sha256}  ${jar}" | sha256sum -c -

tlc() {
  local dir="$1"
  (cd "$dir" && java -Djava.io.tmpdir="$dir" -XX:+UseParallelGC -cp "$jar" tlc2.TLC \
    -workers auto -config SyncOutbox.cfg SyncOutbox.tla)
}

clean="$work/clean"
mkdir -p "$clean"
cp "$here/SyncOutbox.tla" "$here/SyncOutbox.cfg" "$clean/"
tlc "$clean" | tee "$work/clean.log"
grep -q "Model checking completed. No error has been found." "$work/clean.log"

mutate() {
  local name="$1" expect="$2" from="$3" to="$4"
  local dir="$work/$name"
  mkdir -p "$dir"
  cp "$here/SyncOutbox.cfg" "$dir/"
  python3 - "$here/SyncOutbox.tla" "$dir/SyncOutbox.tla" "$from" "$to" <<'PY'
import sys
source, target, old, new = sys.argv[1:]
text = open(source).read()
if text.count(old) != 1:
    raise SystemExit(f"mutation anchor not found exactly once: {old!r}")
open(target, "w").write(text.replace(old, new))
PY
  if tlc "$dir" > "$work/$name.log" 2>&1; then :; fi
  if grep -q "$expect" "$work/$name.log"; then
    echo "MUTATION CAUGHT: $name ($expect)"
  else
    echo "MUTATION MISSED: $name" >&2
    tail -20 "$work/$name.log" >&2
    exit 1
  fi
}

mutate no-client-id-dedup "Invariant Invariants is violated" \
  "IF m \\in hubSeen THEN @ ELSE @ + 1" "@ + 1"
mutate resume-past-retention "Invariant Invariants is violated" \
  "/\\ lastEventId >= OldestReplayable" "/\\ TRUE"
mutate reset-clears-archive "Action property SyncKeepsLocalFlags is violated" \
  "/\\ UNCHANGED <<hubVars, localVars, sendVars>>" \
  "/\\ archivedLocal' = [c \\in Chats |-> FALSE] /\\ UNCHANGED <<hubVars, hibernated, sendVars>>"

echo "SyncOutbox model checked clean and all mutations were caught"
