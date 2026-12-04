#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p out/session-dump-tests
"${JAVA_HOME:+$JAVA_HOME/bin/}javac" -encoding UTF-8 -d out/session-dump-tests \
  app/src/io/freemytv/SessionDump.java tests/SessionDumpTest.java
"${JAVA_HOME:+$JAVA_HOME/bin/}java" -Dfile.encoding=UTF-8 -cp out/session-dump-tests io.freemytv.SessionDumpTest
