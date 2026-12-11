#!/bin/bash
# Publishes the libraries to a local repository and compiles compat/kotlin-2.0, an app on Kotlin 2.0, against them.
# It fails when a library needs a newer Kotlin than 2.0 (its metadata or the kotlin-stdlib or coroutines it asks for).
source "$(dirname "$0")/lib.sh"
REPO="$ROOT/build/kotlin-compat-repo"
VERSION=$(sed -n 's/^VERSION_NAME=//p' "$ROOT/gradle.properties")
rm -rf "$REPO"
"$ROOT/gradlew" -p "$ROOT" -Dmaven.repo.local="$REPO" publishToMavenLocal "$@"
"$ROOT/compat/kotlin-2.0/gradlew" -p "$ROOT/compat/kotlin-2.0" -PsdkRepo="$REPO" -PsdkVersion="$VERSION" :app:compileDebugKotlin "$@"
