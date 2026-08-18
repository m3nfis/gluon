#!/usr/bin/env bash
# scripts/update-geolite-db.sh — refresh GeoLite2 .mmdb files from P3TERX/GeoLite.mmdb
set -euo pipefail

DEST_DIR="${1:-src/main/resources}"
BASE_URL="https://raw.githubusercontent.com/P3TERX/GeoLite.mmdb/download"
FILES=(
  "GeoLite2-City.mmdb"
  "GeoLite2-Country.mmdb"
  "GeoLite2-ASN.mmdb"
)

mkdir -p "$DEST_DIR"
TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

download_one() {
  local file="$1"
  local url="${BASE_URL}/${file}"
  local tmp="${TMP_DIR}/${file}"
  local dest="${DEST_DIR}/${file}"

  echo "Downloading ${file}..."
  if command -v curl >/dev/null 2>&1; then
    curl_args=(-fsSL --retry 5 --retry-delay 2 --retry-all-errors -o "$tmp" "$url")
    if [[ -f "$dest" ]]; then
      curl_args=(-fsSL --retry 5 --retry-delay 2 --retry-all-errors -z "$dest" -o "$tmp" "$url")
    fi
    curl "${curl_args[@]}"
    if [[ ! -s "$tmp" && -f "$dest" ]]; then
      echo "Unchanged ${dest} (remote not newer)"
      return 0
    fi
  else
    wget -q -O "$tmp" "$url"
  fi

  # Reject empty / tiny downloads (likely HTML error pages)
  local size
  size="$(wc -c < "$tmp" | tr -d ' ')"
  if [[ "$size" -lt 1000000 ]]; then
    echo "ERROR: ${file} looks too small (${size} bytes) — aborting" >&2
    exit 1
  fi

  mv -f "$tmp" "$dest"
  echo "Updated ${dest} (${size} bytes)"
}

for f in "${FILES[@]}"; do
  download_one "$f"
done

echo "GeoLite2 databases updated in ${DEST_DIR}"
