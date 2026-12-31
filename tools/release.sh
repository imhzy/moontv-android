#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
export ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
if [[ -n "${JAVA_HOME:-}" ]]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
tools="$ANDROID_HOME/build-tools/35.0.0"
keydir="${MOON_SIGN_DIR:-$HOME/.android/RedmiTV}"
umask 077
mkdir -p "$keydir" dist
keydir=$(cd "$keydir" && pwd -P)
case "$keydir/" in
    "$(pwd -P)/"*) echo "请将 MOON_SIGN_DIR 设为仓库外的私有目录" >&2; exit 1 ;;
esac
if [[ ! -e "$keydir/release.p12" && ! -e "$keydir/signing.pass" ]]; then
    openssl rand -hex 32 > "$keydir/signing.pass"
    keytool -genkeypair -keystore "$keydir/release.p12" -storetype PKCS12 -alias moon \
        -storepass:file "$keydir/signing.pass" -keyalg RSA -keysize 3072 -validity 12000 \
        -dname 'CN=MoonTV Redmi TV, O=Local Build'
fi
[[ -s "$keydir/release.p12" && -s "$keydir/signing.pass" ]] || { echo "缺少签名文件，请恢复 $keydir 的备份"; exit 1; }
if [[ "${1:-}" != "--sign-only" ]]; then
    ./gradlew testDebugUnitTest assembleRelease
fi
out="dist/MoonTV-Redmi-A55.apk"
"$tools/apksigner" sign --ks "$keydir/release.p12" --ks-key-alias moon --ks-pass "file:$keydir/signing.pass" \
    --v4-signing-enabled false --out "$out" app/build/outputs/apk/release/app-release-unsigned.apk
"$tools/apksigner" verify --verbose "$out"
"$tools/zipalign" -c -p 4 "$out"
chmod 644 "$out"
(cd dist && shasum -a 256 MoonTV-Redmi-A55.apk > SHA256SUMS)
chmod 644 dist/SHA256SUMS
info=$("$tools/aapt" dump badging "$out" | sed -n '/^package: /p')
code=$(printf '%s' "$info" | sed -n "s/.*versionCode='\\([^']*\\)'.*/\\1/p")
name=$(printf '%s' "$info" | sed -n "s/.*versionName='\\([^']*\\)'.*/\\1/p")
[[ "$code" =~ ^[0-9]+$ && "$name" =~ ^[0-9.]+$ ]]
printf '{"version":"%s","versionCode":%s,"downloadUrl":"MoonTV-Redmi-A55.apk","sha256":"%s"}\n' \
    "$name" "$code" "$(cut -d' ' -f1 dist/SHA256SUMS)" > dist/version.json
chmod 644 dist/version.json
ls -lh "$out"
