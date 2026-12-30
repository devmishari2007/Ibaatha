#!/usr/bin/env bash
# Fetch the binary libraries this app builds against, from their
# official sources, pinned by SHA-256. They are not stored in this
# repository (text-only snapshot). Re-running is safe: files whose
# hash already matches are skipped. Requires: curl, sha256sum.
set -euo pipefail
cd "$(dirname "$0")"

fetch() {  # dest url sha256
  if [ -f "$1" ] && echo "$3  $1" | sha256sum -c - >/dev/null 2>&1; then
    echo "ok (cached) $1"; return
  fi
  echo "==> $1"
  mkdir -p "$(dirname "$1")"
  curl -fsSL --retry 3 -o "$1.part" "$2"
  echo "$3  $1.part" | sha256sum -c -
  mv "$1.part" "$1"
}

# ZXing core 3.5.3 (Apache-2.0), official Maven Central artifact.
fetch "libs/zxing-core-3.5.3.jar" \
  "https://repo1.maven.org/maven2/com/google/zxing/core/3.5.3/core-3.5.3.jar" \
  "8d8064c1636fdaef7189dd9055c7d59950a8940a12f2293956446ec3c109fd82"

echo "All dependencies present and verified."
