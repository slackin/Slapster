#!/usr/bin/env bash
# Builds app/libs/media3-decoder-ffmpeg.aar: Media3's FFmpeg audio decoder, for
# sound formats that many devices can't decode, such as Dolby Digital in films.
# Google doesn't publish it, because it includes FFmpeg.
#
# Media3 is under the Apache License 2.0. FFmpeg is built without its GPL or
# "nonfree" parts, so it is under the LGPL 2.1 or later.
#
# Usage: scripts/build-ffmpeg-decoder.sh [empty work directory]
# Needs the Android SDK with the NDK and CMake versions below, git and make.
set -euo pipefail

MEDIA3_VERSION=1.11.2 # Keep equal to "media3" in gradle/libs.versions.toml.
FFMPEG_BRANCH=release/6.0 # The one Media3 recommends.
NDK_VERSION=28.2.13676358
DECODERS=(ac3 eac3 dca mlp truehd alac flac)

project="$(cd "$(dirname "$0")/.." && pwd)"
work="${1:-$(mktemp -d)}"
sdk="${ANDROID_HOME:-$(sed -n 's/^sdk.dir=//p' "$project/local.properties")}"
export ANDROID_HOME="$sdk"

cd "$work"
[ -d media ] || git clone --depth 1 --branch "$MEDIA3_VERSION" https://github.com/androidx/media.git
module="$PWD/media/libraries/decoder_ffmpeg"
jni="$module/src/main/jni"
[ -d "$jni/ffmpeg" ] ||
    git clone --depth 1 --branch "$FFMPEG_BRANCH" https://github.com/FFmpeg/FFmpeg.git "$jni/ffmpeg"

(cd "$jni" && ./build_ffmpeg.sh "$module/src/main" "$sdk/ndk/$NDK_VERSION" linux-x86_64 26 "${DECODERS[@]}")

if ! grep -q "Added for Slapster" "$module/build.gradle.kts"; then
    cat >> "$module/build.gradle.kts" <<GRADLE

// Added for Slapster
android {
  ndkVersion = "$NDK_VERSION"
  defaultConfig {
    ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    // Without this, the result would depend on the name of the work directory.
    externalNativeBuild { cmake { arguments += "-DCMAKE_SHARED_LINKER_FLAGS=-Wl,--strip-debug" } }
  }
  // Keeps the names of functions, for crash reports. Slapster's own build takes them out
  // of the app, and puts them in the file for Google Play.
  packaging { jniLibs.keepDebugSymbols += "**/*.so" }
}
GRADLE
fi
(cd media && ./gradlew :lib-decoder-ffmpeg:assembleRelease)

cp "$module"/build*/outputs/aar/*release.aar "$project/app/libs/media3-decoder-ffmpeg.aar"
echo "Built $project/app/libs/media3-decoder-ffmpeg.aar"
