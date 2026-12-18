#!/usr/bin/env bash
# Builds the Monostr monero-lws image named in UPSTREAM (line 1: commit and version, line 2: image tag).
set -euo pipefail
cd "$(dirname "$(readlink -f "$0")")"
commit=$(sed -n 1p UPSTREAM | cut -d' ' -f1)
tag=$(sed -n 2p UPSTREAM)
docker build --build-arg LWS_COMMIT="$commit" -t "$tag" .
echo "built $tag from $commit"
