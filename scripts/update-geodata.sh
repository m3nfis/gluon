#!/usr/bin/env bash
# scripts/update-geodata.sh — refresh GeoLite2 MMDB files and the Photon planet DB.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
GEOLITE_DEST="${GEOLITE_DEST:-$ROOT/src/main/resources}"

"$ROOT/scripts/update-geolite-db.sh" "$GEOLITE_DEST"
"$ROOT/scripts/download-photon-jar.sh"
"$ROOT/scripts/update-photon-db.sh" "$@"
