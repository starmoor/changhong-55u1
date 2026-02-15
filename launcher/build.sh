#!/bin/bash
# 编「简桌面」APK（无双桌面的界面 + 原生执行器 + 开机自动提权）。
# 用法: build.sh [输出.apk，默认 dist/simplelauncher.apk]
set -euo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"
DEFAULT_SDK="$HOME/Library/Android/sdk"
[ -d "$DEFAULT_SDK" ] || DEFAULT_SDK="$HOME/Android/Sdk"
SDK="${ANDROID_SDK_ROOT:-${ANDROID_HOME:-$DEFAULT_SDK}}"
BT="${ANDROID_BUILD_TOOLS:-}"
if [ -z "$BT" ]; then
    for d in "$SDK"/build-tools/*; do
        if [ -x "$d/aapt2" ]; then BT="$d"; fi
    done
fi
[ -x "${BT:-}/aapt2" ] || { echo "未找到 Android build-tools (aapt2)，请设置 ANDROID_SDK_ROOT" >&2; exit 1; }
AJ="${ANDROID_JAR:-}"
if [ -z "$AJ" ]; then
    if [ -f "$SDK/platforms/android-19/android.jar" ]; then
        AJ="$SDK/platforms/android-19/android.jar"
    else
        for f in "$SDK"/platforms/android-*/android.jar; do
            if [ -f "$f" ]; then AJ="$f"; fi
        done
    fi
fi
[ -f "${AJ:-}" ] || { echo "未找到 android.jar，请设置 ANDROID_SDK_ROOT" >&2; exit 1; }
KS="${KEYSTORE:-${DEBUG_KEYSTORE:-$HOME/.android/debug.keystore}}"
KS_PASS="${KEYSTORE_PASS:-android}"
KS_ALIAS="${KEY_ALIAS:-androiddebugkey}"
KEY_PASS="${KEY_PASS:-$KS_PASS}"
NDK_ROOT="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
if [ -z "$NDK_ROOT" ]; then
    for d in "$SDK"/ndk/*; do
        if [ -d "$d/toolchains/llvm/prebuilt" ]; then NDK_ROOT="$d"; fi
    done
fi
NDK=""
for d in "$NDK_ROOT"/toolchains/llvm/prebuilt/*; do
    if [ -x "$d/bin/clang" ]; then NDK="$d"; break; fi
done
[ -n "$NDK" ] || { echo "未找到 Android NDK clang，请设置 ANDROID_NDK_HOME 或 ANDROID_SDK_ROOT" >&2; exit 1; }
OUT="${1:-$DIR/dist/simplelauncher.apk}"
B="$(mktemp -d "${TMPDIR:-/tmp}/launcher-build.XXXXXX")"
trap 'rm -rf "$B"' EXIT

if [ ! -f "$KS" ]; then
    if [ -n "${KEYSTORE:-}" ]; then
        echo "指定的 KEYSTORE 不存在: $KS" >&2; exit 1
    fi
    mkdir -p "$(dirname "$KS")"
    keytool -genkeypair -v -keystore "$KS" -storepass "$KS_PASS" \
        -alias "$KS_ALIAS" -keypass "$KEY_PASS" \
        -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi

# dirtycow / payload 缺失或源码更新时自动重编并同步到 assets
need_exploit=0
for f in dirtycow payload; do
    if [ ! -f "$DIR/assets/$f" ] || [ ! -f "$DIR/../exploit/bin/$f" ] || [ "$DIR/../exploit/bin/$f" -nt "$DIR/assets/$f" ]; then
        need_exploit=1
        break
    fi
done
if [ "$need_exploit" -eq 1 ]; then
    "$DIR/../exploit/build.sh" >/dev/null
    cp "$DIR/../exploit/bin/dirtycow" "$DIR/../exploit/bin/payload" "$DIR/assets/"
fi

mkdir -p "$DIR/libs/armeabi-v7a"
"$NDK/bin/clang" --target=armv7a-linux-androideabi19 --sysroot="$NDK/sysroot" \
    -Wall -Wextra -DJNI_PKG=com_natexu_simplelauncher -marm -march=armv7-a -O1 -fPIC -shared -nostdlib -fvisibility=hidden -fno-stack-protector -fno-builtin \
    -fuse-ld=lld -Wl,-soname,libtvexec.so -Wl,--hash-style=sysv -Wl,--build-id=none -Wl,--no-undefined \
    -Wl,-z,max-page-size=4096 -o "$DIR/libs/armeabi-v7a/libtvexec.so" \
    "$DIR/../exploit/os_exec.c" "$DIR/../exploit/jni_glue.c"
"$NDK/bin/llvm-nm" -D "$DIR/libs/armeabi-v7a/libtvexec.so" | grep -q " T Java_com_natexu_simplelauncher_NativeRunner_nativeRun$" || {
    echo "libtvexec.so 里没有 Java_com_natexu_simplelauncher_NativeRunner_nativeRun" >&2; exit 1; }

mkdir -p "$B/gen" "$B/classes" "$B/dex"
"$BT/aapt2" compile --dir "$DIR/res" -o "$B/res.zip"
"$BT/aapt2" link -o "$B/base.apk" -I "$AJ" --manifest "$DIR/AndroidManifest.xml" \
    -R "$B/res.zip" --java "$B/gen" --min-sdk-version 19 --target-sdk-version 19 -A "$DIR/assets"

javac -encoding UTF-8 -source 8 -target 8 -Xlint:-options -bootclasspath "$AJ" -d "$B/classes" \
    "$DIR"/src/com/natexu/simplelauncher/*.java "$B"/gen/com/natexu/simplelauncher/R.java
jar cf "$B/classes.jar" -C "$B/classes" .
"$BT/d8" --lib "$AJ" --min-api 19 --output "$B/dex" "$B/classes.jar"

cp "$B/base.apk" "$B/withdex.apk"
# 条目时间戳固定为 1980-01-01（与 aapt2 打的条目一致）：同一份源码重复构建产物逐字节相同，也不带构建机的时间
python3 -I - "$B/withdex.apk" "$B/dex/classes.dex" "$DIR/libs/armeabi-v7a/libtvexec.so" <<'EOF'
import sys, zipfile
apk = zipfile.ZipFile(sys.argv[1], "a")
def add(path, name, how):
    zi = zipfile.ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0))
    zi.compress_type = how
    with open(path, "rb") as f:
        apk.writestr(zi, f.read())
add(sys.argv[2], "classes.dex", zipfile.ZIP_DEFLATED)
add(sys.argv[3], "lib/armeabi-v7a/libtvexec.so", zipfile.ZIP_STORED)
apk.close()
EOF
"$BT/zipalign" -f 4 "$B/withdex.apk" "$B/aligned.apk"
mkdir -p "$(dirname "$OUT")"
"$BT/apksigner" sign --ks "$KS" --ks-pass "pass:$KS_PASS" --ks-key-alias "$KS_ALIAS" --key-pass "pass:$KEY_PASS" \
    --min-sdk-version 19 --v4-signing-enabled false --out "$OUT" "$B/aligned.apk"

"$BT/apksigner" verify --print-certs "$OUT" | head -3
shasum -a 256 "$OUT"
