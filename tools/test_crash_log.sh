#!/usr/bin/env bash
# Tests of the crash logs on a PC: the app's cleaning and sending (CrashLog.java is plain Java). With a checkout of the
# Battlefield 2 port (open-bf2-android) beside this one, or in $OPENBF2, its test inbox takes the logs too. Nothing
# leaves this PC.
#   tools/test_crash_log.sh [openbf2142.log ...]      real logs to send through it too
set -euo pipefail
LOGS=(); for f in "$@"; do LOGS+=("$(realpath "$f")"); done
cd "$(dirname "$0")/.."
P=io/github/sami16kazah/openbf2142
OUT="$(mktemp -d)"; SERVER=
trap '[ -z "$SERVER" ] || kill $SERVER; rm -rf "$OUT"' EXIT
mkdir "$OUT/classes" "$OUT/inbox"
java -m jdk.compiler/com.sun.tools.javac.Main -encoding UTF-8 -source 8 -target 8 -Xlint:-options -d "$OUT/classes" \
    "android/app/src/main/java/$P/CrashLog.java" "android/app/src/test/java/$P/CrashLogTest.java"
ARGS=()
for INBOX in "${OPENBF2:-}" ../BF2-Android-Port ../open-bf2-android; do
    [ -n "$INBOX" ] && [ -f "$INBOX/server/crash-logs/test.mjs" ] || continue
    # its list of errors needs Node's SQLite (Node 22.13 or later): nvm's newest goes first
    NEW="$(ls -d "$HOME"/.nvm/versions/node/v*/bin 2>/dev/null | sort -V | tail -1)"; export PATH="${NEW:+$NEW:}$PATH" NODE_NO_WARNINGS=1
    node "$INBOX/server/crash-logs/test.mjs" serve "$OUT/inbox" & SERVER=$!
    for _ in $(seq 50); do [ -s "$OUT/inbox/port" ] && break; sleep 0.1; done
    ARGS=("http://127.0.0.1:$(cat "$OUT/inbox/port")" ${LOGS[@]+"${LOGS[@]}"})
    break
done
[ ${#ARGS[@]} -gt 0 ] || echo "no test inbox (a checkout of open-bf2-android beside this one): the sending is not tested"
java -cp "$OUT/classes" io.github.sami16kazah.openbf2142.CrashLogTest ${ARGS[@]+"${ARGS[@]}"}
