#!/usr/bin/env bash
# "Add mods" with folders, NSIS installers and zips (ModImport.java, SourceFolder.java, NsisInstaller.java) on a PC.
#   tools/test_mod_import.sh                                   small installers made by make_test_installers.py
#   tools/test_mod_import.sh add <empty folder> <installer>    a real one
#   tools/test_mod_import.sh move|copy <empty folder> <mod>    a real mod's folder; move EMPTIES it
set -euo pipefail
cd "$(dirname "$0")/.."
P=io/github/sami16kazah/openbf2142; J=android/app/src/main/java/$P; A=out/android/android.jar
if [ ! -f $A ]; then                                          # only its class names are needed
    mkdir -p out/android
    "$(command -v podman || command -v docker)" run --rm -v "$PWD":/w:z bf2142-android-build bash -c \
        'cp "$(ls -d $ANDROID_HOME/platforms/*/android.jar | tail -1)" /w/out/android/android.jar'
fi
OUT="$(mktemp -d)"; trap 'rm -rf "$OUT"' EXIT
mkdir "$OUT/classes" "$OUT/files" "$OUT/tmp"
java -m jdk.compiler/com.sun.tools.javac.Main -encoding UTF-8 -source 8 -target 8 -Xlint:-options -cp $A -d "$OUT/classes" \
    -implicit:class -sourcepath android/app/src/main/java "android/app/src/test/java/$P/ModImportTest.java"
if [ $# -eq 0 ]; then python3 tools/make_test_installers.py "$OUT/files"; set -- "$OUT/files"; fi
java -Xmx256m -Djava.io.tmpdir="$OUT/tmp" -cp "$OUT/classes:$A" io.github.sami16kazah.openbf2142.ModImportTest "$@"
