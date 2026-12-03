#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
: "${TRIPLELINK_STORE_PASSWORD:?Set TRIPLELINK_STORE_PASSWORD to a strong private password}"
export TRIPLELINK_KEYSTORE="${TRIPLELINK_KEYSTORE:-$HOME/.android-signing/TripleLink/triplelink.p12}"
mkdir -p "$(dirname "$TRIPLELINK_KEYSTORE")"
umask 077
if [ ! -f "$TRIPLELINK_KEYSTORE" ]; then
  keytool -genkeypair -storetype PKCS12 -keystore "$TRIPLELINK_KEYSTORE" -storepass:env TRIPLELINK_STORE_PASSWORD -keypass:env TRIPLELINK_STORE_PASSWORD -alias triplelink -keyalg RSA -keysize 3072 -validity 10000 -dname 'CN=TripleLink Release'
fi
command -v gradle >/dev/null || { echo 'Install Gradle 9.3.1 and Android SDK API 37.' >&2; exit 1; }
gradle --no-daemon :app:assembleRelease "$@"
echo 'APK: app/build/outputs/apk/release/app-release.apk'
