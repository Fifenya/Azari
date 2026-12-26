#!/bin/sh
# Локальная сборка без gradle: ./build.sh путь/к/Mindustry.jar (JDK 17+). Такой JAR только для ПК.
set -e
rm -rf build && mkdir -p build/classes build/libs
javac --release 17 -encoding UTF-8 -cp "$1" -d build/classes $(find src -name '*.java')
jar cf build/libs/Azari.jar -C build/classes . -C assets . mod.json icon.png
