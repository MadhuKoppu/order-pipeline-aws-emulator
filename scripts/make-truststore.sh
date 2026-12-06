#!/usr/bin/env bash
# Imports the emulator's self-signed CA (~/.aws/emulator/<port>/ca.pem) into
# .local/emulator-truststore.p12 for the JVM.
#
# Only the `emulator` Spring profile and the Maven integration-test config point
# the JVM at this file; production code never references it.
#
# The emulator creates a new CA on every start, so this script compares the
# cert's SHA-256 with the one it last imported and rebuilds when it changed.
# (The emulator also writes its own truststore.p12, but that file is deleted
# when the emulator stops; a copy under .local/ keeps the build reproducible
# and lets us detect cert changes.)
set -euo pipefail

PORT="${EMULATOR_PORT:-9297}"
REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*) EMU_DIR="$(cygpath -m "$USERPROFILE")/.aws/emulator/$PORT" ;;
  *) EMU_DIR="$HOME/.aws/emulator/$PORT" ;;
esac
CA_PEM="${EMULATOR_CA_PEM:-$EMU_DIR/ca.pem}"
OUT_DIR="$REPO_ROOT/.local"
STORE="$OUT_DIR/emulator-truststore.p12"
STAMP="$OUT_DIR/emulator-ca.sha256"
# The store holds only a public CA cert, so its password protects nothing;
# PKCS12 just requires one. Not a secret.
STOREPASS="changeit"

[[ -f "$CA_PEM" ]] || { echo "CA cert not found: $CA_PEM (start the emulator first)" >&2; exit 1; }
command -v keytool >/dev/null || { echo "keytool not found - install a JDK 21 and put its bin/ on PATH" >&2; exit 1; }

if command -v sha256sum >/dev/null; then
  current="$(sha256sum "$CA_PEM" | cut -d' ' -f1)"
else
  current="$(shasum -a 256 "$CA_PEM" | cut -d' ' -f1)"
fi

if [[ -f "$STORE" && -f "$STAMP" && "$(cat "$STAMP")" == "$current" ]]; then
  echo "Trust store is up to date ($STORE)."
  exit 0
fi

mkdir -p "$OUT_DIR"
rm -f "$STORE"
keytool -importcert -noprompt \
  -alias aws-emulator-ca \
  -file "$CA_PEM" \
  -keystore "$STORE" -storetype PKCS12 -storepass "$STOREPASS" >/dev/null
echo "$current" > "$STAMP"
echo "Created $STORE from $CA_PEM (sha256 ${current:0:16}...)."
