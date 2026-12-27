#!/bin/sh
set -eu
cd "$SRCROOT/.."
case "$PLATFORM_NAME" in
    iphonesimulator) platform=IosSimulatorArm64 ;;
    iphoneos) platform=IosArm64 ;;
    *) echo "Unsupported SDK $PLATFORM_NAME" >&2; exit 1 ;;
esac
if [ -z "${JAVA_HOME:-}" ]; then
    JAVA_HOME="$(/usr/libexec/java_home -v '17+')"
    export JAVA_HOME
fi
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
./gradlew --console=plain ":shared:link${CONFIGURATION}Framework${platform}"
