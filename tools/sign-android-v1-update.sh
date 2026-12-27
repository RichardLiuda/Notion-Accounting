#!/bin/bash
# Sign an update for the published Android v1.0 APK on a developer's own machine.
# Never replace ~/.android/debug.keystore or copy the old key into the build tree.
set -euo pipefail
umask 077

fail() {
    printf '%s\n' "$*" >&2
    exit 1
}

[[ $# -eq 1 ]] || fail "用法：$0 /path/to/original/debug.keystore"
[[ -f "$1" && -r "$1" ]] || fail "找不到可读的 v1.0 签名文件"
keystore="$(cd "$(dirname "$1")" && pwd -P)/$(basename "$1")"
root="$(cd "$(dirname "$0")/.." && pwd -P)"
cd "$root"

# Public certificate, not a private key. Derived from the project's GitHub v1.0 release.
expected=7aa0096bd21e98bd9a3c6a125c0c1b59167e419c014d6c7de8b41eb122841842
package=com.RichardLiu.notionaccounting
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
bt="$sdk/build-tools/37.0.0"
for tool in apksigner aapt zipalign; do
    [[ -x "$bt/$tool" ]] || fail "请安装 Android SDK Build Tools 37.0.0 并设置 ANDROID_HOME"
done
for tool in keytool shasum; do
    command -v "$tool" >/dev/null || fail "缺少命令 $tool"
done

dest="$root/build/delivery"
mkdir -p "$dest"
tmp="$(mktemp -d "$dest/.v1-sign.XXXXXX")"
trap 'rm -rf "$tmp"' EXIT
# Android Studio uses these defaults for its generated debug keystore. A custom
# store may supply overrides through the local shell, never in version control.
alias_name="${NOTION_V1_KEY_ALIAS:-androiddebugkey}"
store_password="${NOTION_V1_STORE_PASSWORD:-android}"
key_password="${NOTION_V1_KEY_PASSWORD:-$store_password}"
unset NOTION_V1_STORE_PASSWORD NOTION_V1_KEY_PASSWORD
V1_STORE_PASS="$store_password" keytool -exportcert -alias "$alias_name" \
    -keystore "$keystore" -storepass:env V1_STORE_PASS -file "$tmp/signer.der" \
    > /dev/null 2>&1 || fail "无法读取证书，请在本机核对密钥文件、别名及口令"
fingerprint="$(shasum -a 256 "$tmp/signer.der" | awk '{print $1}')"
[[ "$fingerprint" == "$expected" ]] || fail "证书与 GitHub v1.0 不匹配，已停止，未签名"
printf '%s\n' '签名证书与 GitHub v1.0 相符'

ANDROID_HOME="$sdk" ./gradlew --console=plain :app:assembleRelease
unsigned="$root/app/build/outputs/apk/release/app-release-unsigned.apk"
[[ -f "$unsigned" ]] || fail "未找到未签名的 Release APK"
"$bt/aapt" dump badging "$unsigned" > "$tmp/package"
grep -Fq "package: name='$package' " "$tmp/package" || fail "正式包名不匹配"
code="$(sed -n "s/^package: .*versionCode='\\([0-9]*\\)'.*/\\1/p" "$tmp/package")"
version="$(sed -n "s/^package: .*versionName='\\([0-9.]*\\)'.*/\\1/p" "$tmp/package")"
[[ -n "$version" && "$code" -gt 1 ]] || fail "版本号不能覆盖 v1.0"
apk="$tmp/update.apk"
V1_STORE_PASS="$store_password" V1_KEY_PASS="$key_password" \
    "$bt/apksigner" sign --ks "$keystore" --ks-key-alias "$alias_name" \
    --ks-pass env:V1_STORE_PASS --key-pass env:V1_KEY_PASS \
    --v4-signing-enabled false --out "$apk" "$unsigned"
unset store_password key_password
"$bt/zipalign" -c -P 16 4 "$apk"
"$bt/apksigner" verify --print-certs "$apk" > "$tmp/certificates"
signed="$(awk '/certificate SHA-256 digest:/ {print $NF}' "$tmp/certificates")"
[[ "$signed" == "$expected" ]] || fail "更新包的最终签名不匹配"
output="$dest/Notion-Accounting-${version}-upgrade.apk"
mv "$apk" "$output"
printf '更新包已验证并保存至 %s\n' "$output"
