#!/bin/bash
# 构建 Retro Music Player（含 HUD 歌词扩展）
# 用法: ./build.sh          -> 编译 debug APK
#       ./build.sh clean    -> 清理后编译
#       ./build.sh test     -> 只跑 HUD 相关单元测试
set -o pipefail
cd "$(dirname "$0")"

JDK="C:/Users/Jin/.jdk21full"
AAPT_SHIM="C:/Users/Jin/.aaptshim/aapt2.exe"
GRADLE_HOME="C:/Users/Jin/Documents/deepseek-harness/default-workspace/toolchain/gradle"
SDK="C:/Users/Jin/Documents/deepseek-harness/default-workspace/toolchain/android-sdk"

if [ ! -x "$JDK/bin/jlink.exe" ]; then
  echo "错误: 缺少完整 JDK 21 (需要 jlink)，路径: $JDK"
  exit 1
fi

if [ ! -f "$AAPT_SHIM" ]; then
  echo "错误: 缺少 aapt2 副本，路径: $AAPT_SHIM"
  exit 1
fi

TASK=":app:assembleNormalDebug"
if [ "$1" = "clean" ]; then
  rm -rf app/build
elif [ "$1" = "test" ]; then
  TASK=":app:testNormalDebugUnitTest"
fi

env -i \
  PATH="/usr/bin:/bin:/c/Windows/system32:/c/Windows" \
  SystemRoot="C:\\Windows" windir="C:\\Windows" \
  TEMP="C:\\Users\\Jin\\AppData\\Local\\Temp" TMP="C:\\Users\\Jin\\AppData\\Local\\Temp" \
  USERPROFILE="C:\\Users\\Jin" LOCALAPPDATA="C:\\Users\\Jin\\AppData\\Local" \
  APPDATA="C:\\Users\\Jin\\AppData\\Roaming" \
  PATHEXT=".COM;.EXE;.BAT;.CMD" HOME="/c/Users/Jin" \
  JAVA_HOME="$JDK" \
  GRADLE_USER_HOME="$GRADLE_HOME" \
  ANDROID_HOME="$SDK" \
  ./gradlew "$TASK" --console=plain --no-configuration-cache \
  -Pandroid.aapt2FromMavenOverride="$AAPT_SHIM"

STATUS=$?
if [ $STATUS -eq 0 ]; then
  echo ""
  if [ "$1" = "test" ]; then
    echo "测试通过:"
    ls app/build/test-results/testNormalDebugUnitTest/*.xml 2>/dev/null
  else
    echo "构建成功:"
    ls -lh app/build/outputs/apk/normal/debug/*.apk
  fi
else
  echo ""
  echo "失败 (exit $STATUS)，日志见上。"
fi
exit $STATUS
