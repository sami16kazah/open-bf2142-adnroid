#!/usr/bin/env bash
# What a native crash writes to the log (android/jni/CrashReport.h): small programs that crash on purpose, on a PC.
#   tools/test_crash_report.sh -v     shows one report
set -euo pipefail
cd "$(dirname "$0")/.."
OUT="$(mktemp -d)"; trap 'rm -rf "$OUT"' EXIT
ulimit -c 0
g++ -std=c++17 -O1 -g -Wall -Wextra -Werror -Wno-infinite-recursion -rdynamic android/jni/test/crash_report.cpp -o "$OUT/test" -ldl -pthread
"$OUT/test" "$@"
