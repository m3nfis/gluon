#!/usr/bin/env bash
# scripts/run-photon.sh — run a self-hosted Photon geocoder (no container, no public API).
#
# First run downloads the Photon 1.x JAR (if needed) and the GraphHopper planet
# database (~62 GB compressed, ~95 GB on disk). Later runs just serve.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PHOTON_DATA_DIR="${PHOTON_DATA_DIR:-$ROOT/photon-data}"
PHOTON_PORT="${PHOTON_PORT:-2322}"
PHOTON_HEAP="${PHOTON_HEAP:-8g}"
PHOTON_VERSION="${PHOTON_VERSION:-1.3.0}"
PHOTON_JAR="${PHOTON_JAR:-$PHOTON_DATA_DIR/photon-${PHOTON_VERSION}.jar}"
BUNDLED_JAVA="$HOME/Documents/GIT/geodata photon/jdk/jdk-21.0.8+9/Contents/Home"

if command -v /usr/libexec/java_home >/dev/null 2>&1; then
  if JAVA_21_HOME="$(/usr/libexec/java_home -v 21 2>/dev/null)"; then
    export JAVA_HOME="$JAVA_21_HOME"
    export PATH="$JAVA_HOME/bin:$PATH"
  fi
fi

java_ok=0
if java -version >/dev/null 2>&1 && java -version 2>&1 | grep -Eq 'version "(21|2[2-9]|[3-9][0-9])'; then
  java_ok=1
fi
if [[ "$java_ok" -eq 0 ]]; then
  if [[ -x "$BUNDLED_JAVA/bin/java" ]]; then
    export JAVA_HOME="$BUNDLED_JAVA"
    export PATH="$JAVA_HOME/bin:$PATH"
  elif [[ -x "${HOMEBREW_PREFIX:-$HOME/homebrew}/opt/openjdk@21/bin/java" ]]; then
    export JAVA_HOME="${HOMEBREW_PREFIX:-$HOME/homebrew}/opt/openjdk@21"
    export PATH="$JAVA_HOME/bin:$PATH"
  fi
fi

if ! command -v java >/dev/null 2>&1 || ! java -version >/dev/null 2>&1; then
  echo "ERROR: Java 21+ is required for Photon." >&2
  echo "Install Temurin 21 or set JAVA_HOME. A bundled JDK is expected at:" >&2
  echo "  $BUNDLED_JAVA" >&2
  exit 1
fi

if [[ ! -f "$PHOTON_JAR" ]]; then
  echo "Photon JAR missing — downloading from GitHub releases..."
  PHOTON_DATA_DIR="$PHOTON_DATA_DIR" PHOTON_VERSION="$PHOTON_VERSION" \
    PHOTON_JAR="$PHOTON_JAR" \
    "$ROOT/scripts/download-photon-jar.sh"
fi

if [[ ! -f "$PHOTON_JAR" ]]; then
  echo "ERROR: Photon jar not found at $PHOTON_JAR" >&2
  exit 1
fi

live="$PHOTON_DATA_DIR/photon_data"
live_kb=0
if [[ -d "$live" ]]; then
  live_kb="$(du -sk "$live" | awk '{print $1}')"
fi

if [[ ! -d "$live" || "$live_kb" -lt 1000000 ]]; then
  echo "No planet Photon database yet — downloading + extracting the worldwide dump."
  echo "This is ~62 GB to download and ~95 GB on disk, and can take many hours."
  PHOTON_DATA_DIR="$PHOTON_DATA_DIR" "$ROOT/scripts/update-photon-db.sh"
fi

echo "Using Java: $(java -version 2>&1 | head -1)"
echo "Serving Photon on http://localhost:${PHOTON_PORT} (data: $live)"
echo "Heap: $PHOTON_HEAP  (override with PHOTON_HEAP; Photon recommends 64 GB RAM for planet)"
exec java "-Xmx${PHOTON_HEAP}" -jar "$PHOTON_JAR" serve \
  -data-dir "$PHOTON_DATA_DIR" -listen-port "$PHOTON_PORT"
