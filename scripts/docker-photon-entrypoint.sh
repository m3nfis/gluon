#!/bin/sh
# scripts/docker-photon-entrypoint.sh — serve Photon against a host-mounted planet DB.
set -eu

DATA_DIR="${PHOTON_DATA_DIR:-/data}"
LISTEN_IP="${PHOTON_LISTEN_IP:-0.0.0.0}"
LISTEN_PORT="${PHOTON_LISTEN_PORT:-2322}"

if [ ! -d "${DATA_DIR}/photon_data/node_1" ]; then
  echo "ERROR: no extracted Photon planet DB at ${DATA_DIR}/photon_data." >&2
  echo "Compose bind-mounts ./photon-data to /data; it does not download the dump." >&2
  echo "On the host, from the repo root:" >&2
  echo "  ./scripts/update-photon-db.sh" >&2
  echo "  docker compose up --build" >&2
  exit 1
fi

exec java -jar /opt/photon/photon.jar serve \
  -data-dir "${DATA_DIR}" \
  -listen-ip "${LISTEN_IP}" \
  -listen-port "${LISTEN_PORT}"
