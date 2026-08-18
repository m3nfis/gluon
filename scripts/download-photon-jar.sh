#!/usr/bin/env bash
# scripts/download-photon-jar.sh — fetch a Photon 1.x release JAR from GitHub.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PHOTON_DATA_DIR="${PHOTON_DATA_DIR:-$ROOT/photon-data}"
PHOTON_VERSION="${PHOTON_VERSION:-}"
FORCE=0

usage() {
  cat <<'EOF'
Usage: download-photon-jar.sh [--force] [--version <tag>]

Downloads photon-<tag>.jar from GitHub releases into PHOTON_DATA_DIR.
Default tag is the latest 1.x GitHub release (currently 1.3.0).
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --force) FORCE=1; shift ;;
    --version)
      PHOTON_VERSION="${2:?--version requires a tag}"
      shift 2
      ;;
    -h|--help) usage; exit 0 ;;
    *)
      echo "Unknown argument: $1" >&2
      usage >&2
      exit 2
      ;;
  esac
done

mkdir -p "$PHOTON_DATA_DIR"

latest_1x_tag() {
  local json tag
  json="$(curl -fsSL --retry 3 --retry-delay 2 \
    -H 'Accept: application/vnd.github+json' \
    -H 'User-Agent: geolocation-service-photon-setup' \
    https://api.github.com/repos/komoot/photon/releases/latest)"
  tag="$(python3 -c 'import json,sys; print(json.load(sys.stdin)["tag_name"])' <<<"$json")"
  if [[ "$tag" == 1.* ]]; then
    printf '%s\n' "$tag"
  else
    printf '1.3.0\n'
  fi
}

if [[ -z "$PHOTON_VERSION" ]]; then
  if ! PHOTON_VERSION="$(latest_1x_tag)"; then
    echo "WARN: could not query GitHub for the latest Photon release; using 1.3.0" >&2
    PHOTON_VERSION="1.3.0"
  fi
fi

PHOTON_JAR="${PHOTON_JAR:-$PHOTON_DATA_DIR/photon-${PHOTON_VERSION}.jar}"
url="https://github.com/komoot/photon/releases/download/${PHOTON_VERSION}/photon-${PHOTON_VERSION}.jar"

if [[ -f "$PHOTON_JAR" && "$FORCE" -eq 0 ]]; then
  size="$(wc -c < "$PHOTON_JAR" | tr -d ' ')"
  if [[ "$size" -gt 10000000 ]]; then
    echo "Photon JAR already present: $PHOTON_JAR (${size} bytes)"
    echo "$PHOTON_JAR"
    exit 0
  fi
  echo "Existing JAR looks too small (${size} bytes) — re-downloading"
fi

tmp="${PHOTON_JAR}.partial"
echo "Downloading Photon ${PHOTON_VERSION} JAR..."
curl -fL --retry 5 --retry-delay 2 --retry-all-errors \
  -C - \
  -o "$tmp" \
  "$url"

size="$(wc -c < "$tmp" | tr -d ' ')"
if [[ "$size" -lt 10000000 ]]; then
  echo "ERROR: downloaded JAR looks too small (${size} bytes)" >&2
  exit 1
fi

mv -f "$tmp" "$PHOTON_JAR"
echo "Installed $PHOTON_JAR (${size} bytes)"
echo "$PHOTON_JAR"
