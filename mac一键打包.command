#!/bin/bash
# 首次运行：chmod +x "mac一键打包.command"，之后可在 Finder 中双击。
# Mac 需安装 Android Studio，并打开项目完成 Android SDK 配置。
# keystore.properties 和原签名密钥需自行复制到 Mac，不能重新生成密钥。

set -u

finish() {
    local status=$?
    printf '\n'
    if [[ -t 0 ]]; then
        read -r -p '按回车键关闭窗口...' _ || true
    fi
    exit "$status"
}
trap finish EXIT

fail() {
    printf '\n错误：%s\n' "$1" >&2
    exit 1
}

# Finder 双击时的工作目录不一定是项目目录。
cd "$(dirname "${BASH_SOURCE[0]}")" || fail '无法进入项目目录。'
PROJECT_DIR="$PWD"
OUTPUT_DIR="$PROJECT_DIR/app/build/outputs/apk/release"
APK_PATH="$OUTPUT_DIR/app-release.apk"

printf '\n[1/3] 检查打包环境...\n'
[[ "$(uname -s)" == 'Darwin' ]] || fail '此脚本用于 macOS，请在 Windows 使用 windows一键打包.bat。'
[[ -f "$PROJECT_DIR/gradlew" ]] || fail '未找到 gradlew，请将此文件放在 Android 项目根目录。'

# Finder 启动的终端可能没有 JAVA_HOME，优先查找 Android Studio 自带的 Java。
if [[ -n "${JAVA_HOME:-}" && ! -x "$JAVA_HOME/bin/java" ]]; then
    printf '提示：JAVA_HOME 无效，本次运行将自动查找 Java。\n'
    unset JAVA_HOME
fi
if [[ -z "${JAVA_HOME:-}" ]]; then
    for java_dir in \
        '/Applications/Android Studio.app/Contents/jbr/Contents/Home' \
        "$HOME/Applications/Android Studio.app/Contents/jbr/Contents/Home"; do
        if [[ -x "$java_dir/bin/java" ]]; then
            export JAVA_HOME="$java_dir"
            break
        fi
    done
fi
if [[ -z "${JAVA_HOME:-}" && -x /usr/libexec/java_home ]]; then
    if java_dir=$(/usr/libexec/java_home 2>/dev/null); then
        export JAVA_HOME="$java_dir"
    fi
fi
if [[ -n "${JAVA_HOME:-}" ]]; then
    export PATH="$JAVA_HOME/bin:$PATH"
fi
command -v java >/dev/null 2>&1 && java -version >/dev/null 2>&1 \
    || fail '未找到可用的 Java，请安装 Android Studio（含自带 Java）或配置 JAVA_HOME。'

# 使用 Mac 的 SDK，不能沿用 Windows 的 local.properties 中的 SDK 路径。
if [[ -f local.properties ]] && grep -Eq '^sdk\.dir[[:space:]]*=[[:space:]]*[A-Za-z][\\]*:' local.properties; then
    fail 'local.properties 中仍是 Windows SDK 路径，请先用 Mac 的 Android Studio 打开项目并配置 SDK。'
fi
if [[ -z "${ANDROID_HOME:-}" ]]; then
    if [[ -n "${ANDROID_SDK_ROOT:-}" && -d "$ANDROID_SDK_ROOT" ]]; then
        export ANDROID_HOME="$ANDROID_SDK_ROOT"
    elif [[ -d "$HOME/Library/Android/sdk" ]]; then
        export ANDROID_HOME="$HOME/Library/Android/sdk"
    fi
fi
[[ -f "$PROJECT_DIR/keystore.properties" ]] \
    || fail '缺少 keystore.properties，请从原项目复制签名配置和对应的原签名密钥到 Mac。'

printf '\n[2/3] 构建签名 Release APK...\n\n'
# 用 sh 执行 wrapper，无需单独给 gradlew 添加执行权限。
if ! /bin/sh "$PROJECT_DIR/gradlew" assembleRelease --console=plain --warning-mode=none; then
    fail '打包失败，请查看上方 Gradle 错误信息。'
fi
[[ -f "$APK_PATH" ]] || fail "Gradle 已完成，但未找到 APK：$APK_PATH"

printf '\n[3/3] BUILD SUCCESSFUL\n'
printf 'APK：%s\n' "$APK_PATH"
printf '大小：%s bytes\n' "$(stat -f '%z' "$APK_PATH")"
printf '\n正在 Finder 中显示 APK...\n'
if ! open -R "$APK_PATH"; then
    printf '提示：未能打开 Finder，请根据上面的 APK 路径手动打开产物目录。\n'
fi
