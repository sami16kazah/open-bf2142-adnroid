#!/usr/bin/env bash
# The launcher's check for incomplete game archives (GameFiles.java) on a PC.
#   tools/test_game_files.sh [game folder, mod]...      real folders, which must be found whole
set -euo pipefail
ARGS=("$@")
cd "$(dirname "$0")/.."
P=io/github/sami16kazah/openbf2142
OUT="$(mktemp -d)"; trap 'rm -rf "$OUT"' EXIT
java -m jdk.compiler/com.sun.tools.javac.Main -encoding UTF-8 -source 8 -target 8 -Xlint:-options -d "$OUT" \
    "android/app/src/main/java/$P/GameFiles.java" "android/app/src/test/java/$P/GameFilesTest.java"
java -Djava.io.tmpdir="$OUT" -cp "$OUT" io.github.sami16kazah.openbf2142.GameFilesTest ${ARGS[@]+"${ARGS[@]}"}
