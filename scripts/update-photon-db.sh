#!/usr/bin/env bash
# scripts/update-photon-db.sh — download / refresh the GraphHopper planet Photon DB.
#
# Official sources:
#   https://github.com/komoot/photon/blob/master/README.md
#   https://github.com/komoot/photon/blob/master/docs/usage.md
#   https://download1.graphhopper.com/public/
#
# GraphHopper does not publish dump diffs. The maintainer stated that
# incremental photon-db downloads are not technically possible:
#   https://discuss.graphhopper.com/t/download-only-incremental-changes-of-photon-db-file/9266
#
# True OSM-diff updates exist only via a Nominatim planet database + Photon's
# `update` command (docs/usage.md). That is a separate multi-hundred-GB
# PostgreSQL stack and is not used here.
#
# What this script *can* do instead of re-fetching 62 GB every run:
#   1. Compare the remote .md5 (+ size) to a local manifest and skip if current
#   2. Resume an interrupted archive with curl -C -
#   3. Unpack into a staging directory and atomically swap photon_data
#      (the official Photon dump-update procedure)
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PHOTON_DATA_DIR="${PHOTON_DATA_DIR:-$ROOT/photon-data}"
PHOTON_DUMP_URL="${PHOTON_DUMP_URL:-https://download1.graphhopper.com/public/photon-db-planet-1.0-latest.tar.bz2}"
FORCE=0
DOWNLOAD_ONLY=0
EXTRACT_ONLY=0
KEEP_ARCHIVE=1
MIN_LIVE_KB=1000000 # ~1 GB; planet is ~95 GB. Anything smaller is a stub.

usage() {
  cat <<'EOF'
Usage: update-photon-db.sh [--force] [--download-only] [--extract-only] [--discard-archive]

Downloads the GraphHopper planet database dump (Photon 1.x schema 1.0) into
PHOTON_DATA_DIR/cache, then extracts it to PHOTON_DATA_DIR/photon_data.

If the remote dump's MD5 matches the last successful download, the 62 GB
transfer is skipped. GraphHopper does not offer dump diffs; a new weekly
dump still requires a full re-download.

Environment:
  PHOTON_DATA_DIR   default: <repo>/photon-data
  PHOTON_DUMP_URL   default: planet 1.0 latest tar.bz2
EOF
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --force) FORCE=1; shift ;;
    --download-only) DOWNLOAD_ONLY=1; shift ;;
    --extract-only) EXTRACT_ONLY=1; shift ;;
    --discard-archive) KEEP_ARCHIVE=0; shift ;;
    -h|--help) usage; exit 0 ;;
    *)
      echo "Unknown argument: $1" >&2
      usage >&2
      exit 2
      ;;
  esac
done

CACHE_DIR="$PHOTON_DATA_DIR/cache"
ARCHIVE="$CACHE_DIR/$(basename "$PHOTON_DUMP_URL")"
MD5_FILE="$ARCHIVE.md5"
MANIFEST="$CACHE_DIR/dump-manifest"
EXTRACTED_MARK="$CACHE_DIR/extracted.md5"
STAGING="$PHOTON_DATA_DIR/photon_data.staging"
LIVE="$PHOTON_DATA_DIR/photon_data"
PREV="$PHOTON_DATA_DIR/photon_data.prev"
UA="geolocation-service-photon-setup"

file_size() {
  local path="$1"
  if [[ ! -f "$path" ]]; then
    echo 0
    return
  fi
  wc -c < "$path" | tr -d ' '
}

dir_kb() {
  local path="$1"
  if [[ ! -d "$path" ]]; then
    echo 0
    return
  fi
  du -sk "$path" | awk '{print $1}'
}

parse_md5() {
  local body="$1"
  local token
  token="$(printf '%s' "$body" | tr -d '\r' | awk '{print $1}')"
  if [[ ! "$token" =~ ^[a-fA-F0-9]{32}$ ]]; then
    echo "ERROR: unrecognized md5 sidecar: ${body:0:80}" >&2
    exit 1
  fi
  printf '%s\n' "$(printf '%s' "$token" | tr 'A-F' 'a-f')"
}

local_md5() {
  local path="$1"
  if command -v md5 >/dev/null 2>&1; then
    md5 -q "$path"
  else
    md5sum "$path" | awk '{print $1}'
  fi
}

remote_headers() {
  curl -fsSL -I --retry 3 --retry-delay 2 -A "$UA" "$PHOTON_DUMP_URL"
}

header_value() {
  local headers="$1" name="$2"
  printf '%s\n' "$headers" | awk -v n="$(printf '%s' "$name" | tr 'A-Z' 'a-z')" '
    BEGIN { IGNORECASE=1 }
    tolower($1) == n ":" {
      sub(/\r$/, "")
      $1 = ""
      sub(/^ /, "")
      print
      exit
    }
  '
}

decompressor() {
  if command -v pbzip2 >/dev/null 2>&1; then
    echo pbzip2
  elif command -v lbzip2 >/dev/null 2>&1; then
    echo lbzip2
  else
    echo bzip2
  fi
}

mkdir -p "$CACHE_DIR"

if [[ "$EXTRACT_ONLY" -eq 0 ]]; then
  echo "Checking remote dump: $PHOTON_DUMP_URL"
  remote_md5_body="$(curl -fsSL --retry 3 --retry-delay 2 -A "$UA" "${PHOTON_DUMP_URL}.md5")"
  remote_md5="$(parse_md5 "$remote_md5_body")"
  printf '%s\n' "$remote_md5_body" > "$MD5_FILE"
  echo "Remote MD5: $remote_md5"

  remote_len=""
  remote_mtime=""
  if headers="$(remote_headers 2>/dev/null)"; then
    remote_len="$(header_value "$headers" Content-Length || true)"
    remote_mtime="$(header_value "$headers" Last-Modified || true)"
    echo "Remote size: ${remote_len:-unknown}  last-modified: ${remote_mtime:-unknown}"
  fi

  skip_download=0
  if [[ "$FORCE" -eq 0 && -f "$ARCHIVE" && -f "$MANIFEST" ]]; then
    local_recorded="$(awk -F= '/^md5=/{print $2}' "$MANIFEST" | tail -1)"
    local_len="$(file_size "$ARCHIVE")"
    if [[ "$local_recorded" == "$remote_md5" ]]; then
      if [[ -z "$remote_len" || "$local_len" == "$remote_len" ]]; then
        echo "Local archive already matches remote MD5 — skipping the planet download."
        skip_download=1
      fi
    fi
  fi

  if [[ "$skip_download" -eq 0 ]]; then
    local_len="$(file_size "$ARCHIVE")"
    if [[ -n "$remote_len" && "$local_len" -gt 0 && "$local_len" -gt "$remote_len" ]]; then
      echo "Local archive is larger than remote — discarding stale partial and restarting."
      rm -f "$ARCHIVE"
    elif [[ -f "$MANIFEST" ]]; then
      old_mtime="$(awk -F= '/^last_modified=/{print substr($0, index($0,$2))}' "$MANIFEST" | tail -1 || true)"
      old_md5="$(awk -F= '/^md5=/{print $2}' "$MANIFEST" | tail -1 || true)"
      if [[ -n "$remote_mtime" && -n "$old_mtime" && "$remote_mtime" != "$old_mtime" && "$old_md5" != "$remote_md5" && -f "$ARCHIVE" ]]; then
        echo "Remote dump changed since the partial/local archive was fetched — restarting download."
        rm -f "$ARCHIVE"
      fi
    fi

    echo "Downloading planet dump (resume enabled). This is ~62 GB and can take hours."
    curl -fL --retry 30 --retry-delay 15 --retry-all-errors \
      -C - \
      -A "$UA" \
      -o "$ARCHIVE" \
      "$PHOTON_DUMP_URL"

    echo "Verifying MD5 (this reads the whole archive)..."
    actual="$(local_md5 "$ARCHIVE")"
    if [[ "$actual" != "$remote_md5" ]]; then
      echo "ERROR: checksum mismatch (expected $remote_md5, got $actual)" >&2
      echo "Delete $ARCHIVE and re-run if the transfer was corrupted." >&2
      exit 1
    fi
    echo "Checksum OK."
  fi

  {
    echo "md5=$remote_md5"
    echo "url=$PHOTON_DUMP_URL"
    echo "content_length=$(file_size "$ARCHIVE")"
    echo "last_modified=${remote_mtime:-}"
    echo "checked_at=$(date -u +%Y-%m-%dT%H:%M:%SZ)"
  } > "$MANIFEST"
fi

if [[ "$DOWNLOAD_ONLY" -eq 1 ]]; then
  echo "Download-only: archive at $ARCHIVE"
  exit 0
fi

if [[ ! -f "$ARCHIVE" ]]; then
  echo "ERROR: archive missing at $ARCHIVE" >&2
  exit 1
fi

archive_md5="$(awk -F= '/^md5=/{print $2}' "$MANIFEST" 2>/dev/null | tail -1 || true)"
if [[ -z "$archive_md5" ]]; then
  echo "Computing archive MD5..."
  archive_md5="$(local_md5 "$ARCHIVE")"
fi

live_kb="$(dir_kb "$LIVE")"
if [[ "$FORCE" -eq 0 && -f "$EXTRACTED_MARK" && -d "$LIVE" && "$live_kb" -ge "$MIN_LIVE_KB" ]]; then
  extracted="$(tr -d '[:space:]' < "$EXTRACTED_MARK")"
  if [[ "$extracted" == "$archive_md5" ]]; then
    echo "photon_data already extracted from this dump ($archive_md5) — nothing to do."
    exit 0
  fi
fi

need_kb=110000000
avail_kb="$(df -k "$PHOTON_DATA_DIR" | awk 'NR==2{print $4}')"
if [[ "$avail_kb" -lt "$need_kb" ]]; then
  echo "ERROR: need ~105 GB free to extract the planet DB (have ${avail_kb} KB)." >&2
  exit 1
fi

echo "Extracting planet database into staging (this can take hours)..."
echo "Stop Photon before this swap if it is currently serving from ${LIVE}."
echo "Decompressor: $(decompressor)"
rm -rf "$STAGING"
mkdir -p "$STAGING"

case "$(decompressor)" in
  pbzip2) pbzip2 -cd "$ARCHIVE" | tar -x -C "$STAGING" ;;
  lbzip2) lbzip2 -cd "$ARCHIVE" | tar -x -C "$STAGING" ;;
  *)      bzip2  -cd "$ARCHIVE" | tar -x -C "$STAGING" ;;
esac

new_db=""
if [[ -d "$STAGING/photon_data" ]]; then
  new_db="$STAGING/photon_data"
elif [[ -d "$STAGING/photon_data/node_1" ]]; then
  new_db="$STAGING/photon_data"
else
  # tarball may already be the photon_data directory contents
  if [[ -d "$STAGING/node_1" ]]; then
    new_db="$STAGING"
  fi
fi

if [[ -z "$new_db" ]]; then
  echo "ERROR: extract finished but no photon_data/node_1 tree was found in $STAGING" >&2
  ls -la "$STAGING" >&2
  exit 1
fi

new_kb="$(dir_kb "$new_db")"
if [[ "$new_kb" -lt "$MIN_LIVE_KB" ]]; then
  echo "ERROR: extracted database looks too small (${new_kb} KB)" >&2
  exit 1
fi

echo "Atomic swap of photon_data (${new_kb} KB)..."
# Official Photon README: never unpack in place of the live DB.
rm -rf "$PREV"
if [[ -d "$LIVE" ]]; then
  mv "$LIVE" "$PREV"
fi
if [[ "$new_db" == "$STAGING" ]]; then
  mv "$STAGING" "$LIVE"
else
  mv "$new_db" "$LIVE"
  rm -rf "$STAGING"
fi
rm -rf "$PREV"

printf '%s\n' "$archive_md5" > "$EXTRACTED_MARK"

if [[ "$KEEP_ARCHIVE" -eq 0 ]]; then
  echo "Discarding archive $ARCHIVE"
  rm -f "$ARCHIVE"
fi

echo "Planet Photon database ready at $LIVE"
echo "Start it with: ./scripts/run-photon.sh"
