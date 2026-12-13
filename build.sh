#!/bin/bash
# 全能影视 v1.0.0 构建脚本（单会话前台跑：代理密码每会话不同，CA 随 VM 换）
# v1.0.43 P0-13/P1-48：set -e 失败立即退出；构建前删旧 APK；删 gradle --stop
#（已用 --no-daemon，不用停守护进程；--stop 还会杀掉并行的构建）；
# APK 文件名从 versionName 派生，不写死。
set -eu
export JAVA_HOME=~/workspace/.toolchain/jdk21
export JAVA_TOOL_OPTIONS="-Djava.net.preferIPv4Stack=true"
export GRADLE_USER_HOME=~/workspace/.gradle-home
export PATH="$JAVA_HOME/bin:$HOME/workspace/.toolchain/gradle-9.4.1/bin:$PATH"

# v1.0.47 P2-17：构建互斥——并行跑两个 build.sh 会互相覆盖
# gradle.properties 里的代理密码（每会话一份，旧的立即失效），先跑的
# 构建中途读到失效密码即代理认证失败；已有另一构建在跑即退出。
# 锁文件放 GRADLE_USER_HOME，不进仓库。
if command -v flock >/dev/null 2>&1; then
  mkdir -p "$GRADLE_USER_HOME"
  exec 9>"$GRADLE_USER_HOME/build.lock"
  if ! flock -n 9; then
    echo "another build is already running — exit"
    exit 1
  fi
else
  echo "WARNING: flock not found — skip build mutual exclusion"
fi

PROXY_URL="${https_proxy:-${http_proxy:-}}"
PROXY_USER=$(echo "$PROXY_URL" | sed -n 's|.*://\([^:]*\):[^@]*@.*|\1|p')
PROXY_PASS=$(echo "$PROXY_URL" | sed -n 's|.*://[^:]*:\([^@]*\)@.*|\1|p')
PROXY_HOST=$(echo "$PROXY_URL" | sed -n 's|.*@\([^:]*\):.*|\1|p')
PROXY_PORT=$(echo "$PROXY_URL" | sed -n 's|.*:\([0-9]*\)$|\1|p')
# v1.0.52 P2-4：无代理环境变量时不写空代理配置——空 proxyHost 是否被
# Gradle 忽略静态看不出来，不写等于没代理，比写空值稳妥。
if [ -n "$PROXY_HOST" ]; then
cat > "$GRADLE_USER_HOME/gradle.properties" <<PROPS
systemProp.http.proxyHost=$PROXY_HOST
systemProp.http.proxyPort=$PROXY_PORT
systemProp.http.proxyUser=$PROXY_USER
systemProp.http.proxyPassword=$PROXY_PASS
systemProp.http.nonProxyHosts=localhost|127.0.0.1
systemProp.https.proxyHost=$PROXY_HOST
systemProp.https.proxyPort=$PROXY_PORT
systemProp.https.proxyUser=$PROXY_USER
systemProp.https.proxyPassword=$PROXY_PASS
systemProp.https.nonProxyHosts=localhost|127.0.0.1
PROPS
echo "proxy refreshed: $PROXY_HOST:$PROXY_PORT user $PROXY_USER"
else
  : > "$GRADLE_USER_HOME/gradle.properties"
  echo "no proxy env — skip proxy config"
fi
# v1.0.52 P1-2：失败路径也要清代理密码——只在脚本末尾清，测试/编包
# 失败退出时密码就留在 gradle.properties 里。用 EXIT trap 兜住所有退出路径。
trap 'sed -i "/proxyPassword/d" "$GRADLE_USER_HOME/gradle.properties" 2>/dev/null || true' EXIT

# 出口 CA 重导进 JDK cacerts（VM 换机后证书会换，旧指纹会握手失败）
keytool -delete -alias hatch-egress-ca -keystore "$JAVA_HOME/lib/security/cacerts" -storepass changeit -noprompt 2>/dev/null || true
keytool -importcert -alias hatch-egress-ca -file /etc/ssl/certs/hatch-egress-ca.pem -keystore "$JAVA_HOME/lib/security/cacerts" -storepass changeit -noprompt
echo "CA fingerprint in cacerts now:"
keytool -list -keystore "$JAVA_HOME/lib/security/cacerts" -storepass changeit -alias hatch-egress-ca 2>&1 | grep -i fingerprint
echo "current CA file fingerprint:"
openssl x509 -in /etc/ssl/certs/hatch-egress-ca.pem -noout -fingerprint -sha256

# v1.0.52 P2-6：cd 写死主仓会编错树——改成脚本所在目录（即本 worktree）。
cd "$(dirname "$0")"
# v1.0.43 P0-13：构建前删旧包——assemble 失败时不许把上次残留的
# app-release.apk 当新版复制出去。
rm -f app/build/outputs/apk/release/app-release.apk
# v1.0.12：先跑 JVM 单元测试（BoxConfig / LivePlaylist / SpiderJson），
# 不通过不编包；再编 release（R8 瘦身，见 app/build.gradle.kts）。
if ! gradle :app:testDebugUnitTest --no-daemon -Dorg.gradle.daemon=false; then
  echo "UNIT TESTS FAILED — stop, do not build APK"
  exit 1
fi
if ! gradle :app:assembleRelease --no-daemon -Dorg.gradle.daemon=false; then
  echo "ASSEMBLE FAILED — stop, do not copy APK"
  exit 1
fi
ls -lh app/build/outputs/apk/release/ 2>/dev/null || echo "NO APK"
# v1.0.43 P0-13：APK 文件名从 versionName 派生，不写死。
VN=$(sed -n 's/^[[:space:]]*versionName = "\(.*\)"/\1/p' app/build.gradle.kts | head -n 1)
# v1.0.47 P1-6：versionName 抽不到时直接退出，不产出“全能影视-v.apk”
# 这种看不出版本的包（versionName 行格式一改，sed 就抽不到）。
[ -n "$VN" ] || { echo "versionName parse failed"; exit 1; }
VC=$(sed -n 's/^[[:space:]]*versionCode = \([0-9]*\)/\1/p' app/build.gradle.kts | head -n 1)
[ -n "$VC" ] || { echo "versionCode parse failed"; exit 1; }
cp -f app/build/outputs/apk/release/app-release.apk "全能影视-v${VN}.apk" && ls -lh "全能影视-v${VN}.apk"
# v1.0.47 P1-6：核对编出 APK 的实际版本与 build.gradle.kts 一致——
# versionCode 忘升时编出的包与已装版同 versionCode，覆盖安装会被系统
# 拒装/静默不升级。版本号一律从 build.gradle.kts 动态读，不写死。
SDK_DIR=$(sed -n 's/^sdk.dir=//p' local.properties | head -n 1)
[ -z "$SDK_DIR" ] && SDK_DIR=~/workspace/ayu-app/sdk
AAPT=$(ls "$SDK_DIR"/build-tools/*/aapt 2>/dev/null | sort -V | tail -n 1)
if [ -n "$AAPT" ] && [ -x "$AAPT" ]; then
  BADGING=$("$AAPT" dump badging "全能影视-v${VN}.apk" | head -n 1)
  APK_VC=$(echo "$BADGING" | sed -n "s/.*versionCode='\([0-9]*\)'.*/\1/p")
  APK_VN=$(echo "$BADGING" | sed -n "s/.*versionName='\([^']*\)'.*/\1/p")
  echo "APK badging: versionCode=$APK_VC versionName=$APK_VN (gradle: $VC / $VN)"
  [ "$APK_VC" = "$VC" ] || { echo "versionCode mismatch: APK $APK_VC != gradle $VC"; exit 1; }
  [ "$APK_VN" = "$VN" ] || { echo "versionName mismatch: APK $APK_VN != gradle $VN"; exit 1; }
  # versionCode 再与 NEXT_VERSION.md 的期望值比对一次（有机器可读的
  # versionCode 行时才比；没有就跳过、不硬拦）。
  EXPECTED_VC=$(grep -oE "versionCode[^0-9]*[0-9]+" NEXT_VERSION.md 2>/dev/null | grep -oE "[0-9]+" | head -n 1 || true)
  if [ -n "$EXPECTED_VC" ]; then
    [ "$APK_VC" = "$EXPECTED_VC" ] || { echo "versionCode mismatch: APK $APK_VC != NEXT_VERSION.md $EXPECTED_VC"; exit 1; }
    echo "versionCode matches NEXT_VERSION.md ($EXPECTED_VC)"
  else
    echo "NEXT_VERSION.md has no parseable expected versionCode — skip that check"
  fi
else
  echo "WARNING: aapt not found under $SDK_DIR — skip APK version check"
fi
# v1.0.52 P1-1：验签名身份——密钥文件被换/被重建也能编出包，装不上旧版
# 时才发现。比对 APK 签名指纹与 pinned debug.keystore 的期望值（指纹
# 6F:42:BF:17:…:E2:B8:E2，与已发 v1.0.49 一致；apksigner 输出是无冒号小写，
# 比较前两边都去掉冒号、转大写）。
EXPECTED_CERT="6F:42:BF:17:9C:4A:8F:3A:7C:B4:3D:B5:5B:6B:15:08:94:68:6E:74:98:67:E4:19:2E:59:26:EF:02:E2:B8:E2"
APKSIGNER=$(ls "$SDK_DIR"/build-tools/*/apksigner 2>/dev/null | sort -V | tail -n 1)
if [ -n "$APKSIGNER" ] && [ -x "$APKSIGNER" ]; then
  # v1.0.51 P1-20 注：apksigner 是 Java 程序，沙箱默认 POSIX locale 下
  # 中文 APK 文件名会烂成 ?（FileNotFoundException），stdout 为空、
  # 指纹比对恒失败；LC_ALL=C.UTF-8 才打得开（已实测指纹一致）。
  APK_CERT_RAW=$(LC_ALL=C.UTF-8 "$APKSIGNER" verify --print-certs "全能影视-v${VN}.apk" 2>/dev/null | sed -n "s/^Signer #1 certificate SHA-256 digest: //p" | head -n 1 || true)
  APK_CERT=$(echo "$APK_CERT_RAW" | tr -d ':' | tr 'a-f' 'A-F')
  EXPECTED_NORM=$(echo "$EXPECTED_CERT" | tr -d ':' | tr 'a-f' 'A-F')
  echo "APK signer SHA-256: $APK_CERT_RAW (expected: $EXPECTED_CERT)"
  [ "$APK_CERT" = "$EXPECTED_NORM" ] || { echo "signer fingerprint mismatch: APK not signed by pinned debug.keystore"; exit 1; }
  echo "APK signer matches pinned debug.keystore"
else
  echo "WARNING: apksigner not found under $SDK_DIR — skip APK signer check"
fi
# v1.0.47 P2-17：构建跑完清掉 gradle.properties 里的代理密码行——密码
# 每会话一份，留着也没用；下次跑 build.sh 会从当前会话现取现写。
sed -i '/proxyPassword/d' "$GRADLE_USER_HOME/gradle.properties" || true
