#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
mode=${1:-all}
case "$mode" in
  all|jni|jna|ffm) ;;
  *) echo 'Usage: bash run.sh [all|jni|jna|ffm]' >&2; exit 2 ;;
esac
: "${JAVA_HOME:?Set JAVA_HOME to your JDK directory}"
java="$JAVA_HOME/bin/java"
javac="$JAVA_HOME/bin/javac"
case "$(uname -s)" in
  Linux) platform=linux; ext=so; cc=(gcc -O2 -std=c11 -pthread -shared -fPIC) ;;
  Darwin) platform=darwin; ext=dylib; cc=(clang -O2 -std=c11 -pthread -dynamiclib) ;;
  *) echo 'Use run.ps1 on Windows' >&2; exit 2 ;;
esac
mkdir -p target
if [[ $mode == all || $mode == jni ]]; then
  "$javac" -d target -h target Pipeline.java Demo.java JniStream.java
  "${cc[@]}" -Itarget -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/$platform" \
    stream.c bridge.c -o "target/libstreamjni.$ext"
  "$java" --enable-native-access=ALL-UNNAMED -Xcheck:jni -cp target JniStream
  if [[ ${2:-} == bench ]]; then "$java" --enable-native-access=ALL-UNNAMED -cp target JniStream bench; fi
fi
if [[ $mode != jni ]]; then
  "${cc[@]}" stream.c -o "target/libstream.$ext"
fi
if [[ $mode == all || $mode == jna ]]; then
  jar=../jna/target/dependency/jna-5.16.0.jar
  if [[ ! -f $jar ]]; then
    mvn -q -f ../jna/pom.xml org.apache.maven.plugins:maven-dependency-plugin:3.3.0:copy-dependencies
  fi
  "$javac" -cp "target:$jar" -d target Pipeline.java Demo.java JnaStream.java
  "$java" --enable-native-access=ALL-UNNAMED -cp "target:$jar" JnaStream
  if [[ ${2:-} == bench ]]; then "$java" --enable-native-access=ALL-UNNAMED -cp "target:$jar" JnaStream bench; fi
fi
if [[ $mode == all || $mode == ffm ]]; then
  "$javac" --release 22 -d target Pipeline.java Demo.java FfmStream.java
  "$java" --enable-native-access=ALL-UNNAMED -cp target FfmStream
  if [[ ${2:-} == bench ]]; then "$java" --enable-native-access=ALL-UNNAMED -cp target FfmStream bench; fi
fi
