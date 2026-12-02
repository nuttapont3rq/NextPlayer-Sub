#!/usr/bin/env bash
# Downloads the sherpa-onnx AAR into app/libs and verifies its SHA-256.
# Used by CI and by local builds; the AAR is deliberately not committed (50 MB binary).
set -euo pipefail

SHERPA_VERSION="${SHERPA_VERSION:-2.0.3}"
SHERPA_SHA256="${SHERPA_SHA256:-4c766e2e74c9d33d595338c21fe3b305c73ba45d47e96a235675c33142a2ec50}"
ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
LIB_DIR="$ROOT_DIR/app/libs"
AAR="$LIB_DIR/sherpa-onnx-${SHERPA_VERSION}.aar"

mkdir -p "$LIB_DIR"

if [[ -f "$AAR" ]] && echo "${SHERPA_SHA256}  ${AAR}" | sha256sum -c --status - ; then
    echo "sherpa-onnx ${SHERPA_VERSION} already present and verified"
    exit 0
fi

echo "Downloading sherpa-onnx ${SHERPA_VERSION} ..."
curl -fL --retry 3 --retry-delay 2 -o "$AAR.part" \
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/v${SHERPA_VERSION}/sherpa-onnx-${SHERPA_VERSION}.aar"
echo "${SHERPA_SHA256}  ${AAR}.part" | sha256sum -c -
mv "$AAR.part" "$AAR"
echo "OK: $AAR"
