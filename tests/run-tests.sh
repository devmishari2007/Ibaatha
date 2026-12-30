#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
JAVA_HOME="${JAVA_HOME:-$HOME/workspace/android-toolchain/jdk}"
export PATH="$JAVA_HOME/bin:$PATH"
# sandbox proxy env intercepts Java loopback sockets; tests are local-only
unset http_proxy https_proxy HTTP_PROXY HTTPS_PROXY ALL_PROXY all_proxy
mkdir -p build/test-classes
javac -encoding UTF-8 -d build/test-classes \
  src/com/defha/ibaatha/Model.java \
  src/com/defha/ibaatha/Crypto.java \
  src/com/defha/ibaatha/Protocol.java \
  src/com/defha/ibaatha/FileDestStore.java \
  src/com/defha/ibaatha/HttpShare.java \
  tests/TestMain.java
LANG=C.UTF-8 LC_ALL=C.UTF-8 java -Dfile.encoding=UTF-8 -Dsun.jnu.encoding=UTF-8 -Djava.net.preferIPv4Stack=true -cp build/test-classes com.defha.ibaatha.TestMain
