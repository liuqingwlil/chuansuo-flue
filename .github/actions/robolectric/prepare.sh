#!/usr/bin/env bash
set -euo pipefail

# Robolectric's Maven resolver uses the project-local repository in app/build.gradle.
prepare_sdk() {
  local version="$1" digest="$2"
  local path="org/robolectric/android-all-instrumented/$version/android-all-instrumented-$version.jar"
  local jar=".gradle/robolectric-maven/$path"
  if [[ -f "$jar" ]] && echo "$digest  $jar" | sha256sum --check --status; then
    echo "Verified cached SDK $version"
    return
  fi

  mkdir -p "$(dirname "$jar")"
  local repository
  for repository in https://repo.maven.apache.org/maven2 https://maven-central.storage-download.googleapis.com/maven2; do
    if curl --fail --silent --show-error --connect-timeout 15 --max-time 120 \
        --retry 2 --retry-max-time 45 --output "$jar.part" "$repository/$path" &&
        echo "$digest  $jar.part" | sha256sum --check --status; then
      mv "$jar.part" "$jar"
      echo "Verified SDK $version from $repository"
      return
    fi
    echo "Could not obtain verified SDK $version from $repository" >&2
  done
  return 1
}

# Android API 28, 32 (targetSdk) and 35.
prepare_sdk 9-robolectric-4913185-2-i7 dbb1c88987b54cef3132695a1b4d2f4851ba06286a6fa7d15772f98fd1f0cdf7
prepare_sdk 12.1-robolectric-8229987-i7 4bcf8fde62de31d0c6d6b98bd667abc9da526d46848d31284b5238ca6192c3ca
prepare_sdk 15-robolectric-12650502-i7 33c2d7cc4186d4605269d5d411fa1818972c5b30a9f70bfbbd3d430b076af52f
