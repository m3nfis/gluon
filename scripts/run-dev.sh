#!/usr/bin/env bash
# scripts/run-dev.sh — run Spring Boot with Java 17 (project target)
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

BUNDLED_JAVA="$HOME/Documents/GIT/geodata photon/jdk/jdk-21.0.8+9/Contents/Home"
BREW_PREFIX="${HOMEBREW_PREFIX:-$HOME/homebrew}"

if [[ -x "$BREW_PREFIX/bin/mvn" ]]; then
  export PATH="$BREW_PREFIX/bin:$PATH"
fi

if command -v /usr/libexec/java_home >/dev/null 2>&1; then
  if JAVA_HOME_CANDIDATE="$(/usr/libexec/java_home -v 17 2>/dev/null)"; then
    export JAVA_HOME="$JAVA_HOME_CANDIDATE"
    export PATH="$JAVA_HOME/bin:$PATH"
  elif JAVA_HOME_CANDIDATE="$(/usr/libexec/java_home -v 21 2>/dev/null)"; then
    export JAVA_HOME="$JAVA_HOME_CANDIDATE"
    export PATH="$JAVA_HOME/bin:$PATH"
  fi
fi

if ! java -version >/dev/null 2>&1; then
  if [[ -x "$BUNDLED_JAVA/bin/java" ]]; then
    export JAVA_HOME="$BUNDLED_JAVA"
    export PATH="$JAVA_HOME/bin:$PATH"
  elif [[ -x "$BREW_PREFIX/opt/openjdk@21/bin/java" ]]; then
    export JAVA_HOME="$BREW_PREFIX/opt/openjdk@21"
    export PATH="$JAVA_HOME/bin:$PATH"
  fi
fi

if ! command -v mvn >/dev/null 2>&1; then
  echo "ERROR: Maven not found. Install with: $BREW_PREFIX/bin/brew install maven" >&2
  exit 1
fi

if ! java -version >/dev/null 2>&1; then
  echo "ERROR: Java 17+ not found (Java 21 is fine; the project compiles to 17)." >&2
  exit 1
fi

echo "Using Java: $(java -version 2>&1 | head -1)"
echo "Photon expected at: ${PHOTON_BASE_URL:-http://localhost:2322}"

if [[ ! -f src/main/resources/GeoLite2-City.mmdb ]]; then
  echo "GeoLite2 DBs missing — downloading via update-geolite-db.sh..."
  ./scripts/update-geolite-db.sh src/main/resources
fi

exec mvn spring-boot:run -Dspring-boot.run.profiles=dev "$@"
