#!/bin/bash
# 全能影视构建脚本：跑单元测试，通过后编 release 包。
set -eu
cd "$(dirname "$0")"

GRADLE="${GRADLE:-gradle}"
if ! command -v "$GRADLE" >/dev/null 2>&1; then
  echo "找不到 Gradle，请先安装 Gradle 9.4.1 并加入 PATH，或用 GRADLE=/path/to/gradle 指定。" >&2
  exit 1
fi

"$GRADLE" :app:testDebugUnitTest --no-daemon
"$GRADLE" :app:assembleRelease --no-daemon

echo "APK 在 app/build/outputs/apk/release/ 下"
ls -l app/build/outputs/apk/release/*.apk
