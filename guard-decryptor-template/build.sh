#!/bin/bash
# 编出 decryptor.jar（dex jar：ZIP 里只有 classes.dex，不含接口类）。
set -e
JDK="$HOME/workspace/.toolchain/jdk21"
export PATH="$JDK/bin:$PATH"
D8="$HOME/workspace/ayu-app/sdk/build-tools/36.0.0/d8"
cd "$(dirname "$0")"
rm -rf out decryptor.jar
mkdir -p out/if out/impl out/dex
"$JDK/bin/javac" -d out/if compile-only/com/ayu/video/GuardDecryptor.java
"$JDK/bin/javac" -cp out/if -d out/impl src/com/example/guard/MyDecryptor.java
"$D8" --output out/dex out/impl/com/example/guard/MyDecryptor.class
cd out/dex && zip -q ../../decryptor.jar classes.dex && cd ../..
echo "--- decryptor.jar 内容（应只有 classes.dex）---"
unzip -l decryptor.jar
