#!/usr/bin/env bash
# Builds the AWS Emulator image and runs it in Docker, then waits until it is healthy.
#
# Usage: ./scripts/start-emulator.sh            (start, or restart if already running)
#        ./scripts/start-emulator.sh --stop     (stop and remove the container)
#
# The emulator writes per-run files (credentials, SDK config, CA cert) to
# ~/.aws/emulator/<port>/ inside the container. We bind-mount that directory so
# the files are visible on the host. They are regenerated on every start and
# deleted when the emulator stops, so re-run make-truststore.sh after a restart.
set -euo pipefail

PORT="${EMULATOR_PORT:-9297}"
IMAGE="${EMULATOR_IMAGE:-aws-emulator}"
CONTAINER="${EMULATOR_CONTAINER:-aws-emulator}"
HEALTH_TIMEOUT_SECONDS="${EMULATOR_HEALTH_TIMEOUT:-90}"
REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*) IS_WINDOWS=1 ;;
  *) IS_WINDOWS=0 ;;
esac

if [[ "$IS_WINDOWS" == 1 ]]; then
  # Git Bash: use the Windows profile path, and stop MSYS rewriting the
  # container-side path (/home/emulator/...) into a Windows path.
  HOST_EMU_DIR="$(cygpath -m "$USERPROFILE")/.aws/emulator"
  CONTAINER_EMU_DIR="/home/emulator/.aws/emulator"
  # With path conversion off, host paths given to docker.exe must already be
  # Windows paths.
  export MSYS_NO_PATHCONV=1
  REPO_ROOT="$(cygpath -m "$REPO_ROOT")"
  HOME_ARGS=()
else
  # macOS/Linux, as documented: run with the same HOME as the host and mount at
  # the same path, so any absolute paths the emulator writes into its generated
  # files are also valid on the host.
  HOST_EMU_DIR="$HOME/.aws/emulator"
  CONTAINER_EMU_DIR="$HOME/.aws/emulator"
  HOME_ARGS=(-e "HOME=$HOME")
fi
CA_PEM="$HOST_EMU_DIR/$PORT/ca.pem"

if [[ "${1:-}" == "--stop" ]]; then
  docker rm -f "$CONTAINER" >/dev/null 2>&1 && echo "Stopped $CONTAINER." || echo "$CONTAINER was not running."
  exit 0
fi

command -v docker >/dev/null || { echo "docker not found on PATH" >&2; exit 1; }
docker info >/dev/null 2>&1 || { echo "Docker daemon is not running (start Docker Desktop)" >&2; exit 1; }

case "$(docker info --format '{{.Architecture}}')" in
  aarch64|arm64) ARCH=aarch64 ;;
  *) ARCH=x86_64 ;;
esac

echo "==> Building image '$IMAGE' ($ARCH)"
docker build -q -t "$IMAGE" --build-arg "EMULATOR_ARCH=$ARCH" "$REPO_ROOT/docker" >/dev/null

echo "==> Starting container '$CONTAINER' on 127.0.0.1:$PORT"
docker rm -f "$CONTAINER" >/dev/null 2>&1 || true
mkdir -p "$HOST_EMU_DIR"
# Remove a stale cert from a previous run so the health check can't use it.
rm -f "$CA_PEM"
docker run -d --name "$CONTAINER" \
  --memory=2g --memory-swap=2g \
  -p "127.0.0.1:$PORT:$PORT" \
  "${HOME_ARGS[@]}" \
  -v "$HOST_EMU_DIR:$CONTAINER_EMU_DIR" \
  "$IMAGE" -p "$PORT" --telemetry off >/dev/null

echo "==> Waiting for https://127.0.0.1:$PORT/__admin/health (timeout ${HEALTH_TIMEOUT_SECONDS}s)"
deadline=$(( $(date +%s) + HEALTH_TIMEOUT_SECONDS ))
until [[ -f "$CA_PEM" ]] && curl -fsS --cacert "$CA_PEM" "https://127.0.0.1:$PORT/__admin/health" >/dev/null 2>&1; do
  if ! docker ps -q -f "name=^${CONTAINER}$" | grep -q .; then
    echo "Container exited. Logs:" >&2; docker logs "$CONTAINER" >&2 || true; exit 1
  fi
  if (( $(date +%s) > deadline )); then
    echo "Timed out waiting for the emulator. Logs:" >&2; docker logs --tail 50 "$CONTAINER" >&2; exit 1
  fi
  sleep 1
done

echo "==> AWS Emulator is healthy. Generated files: $HOST_EMU_DIR/$PORT/"
echo "    Next: source ./scripts/emulator-env.sh && ./scripts/make-truststore.sh"
