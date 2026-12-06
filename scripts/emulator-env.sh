# shellcheck shell=bash
# Points AWS CLI / SDKs at the local AWS Emulator. Must be SOURCED, not executed:
#
#   source ./scripts/emulator-env.sh
#
# Variables follow https://docs.aws.amazon.com/emulator/latest/userguide/point-sdk-to-emulator.html

if [[ "${BASH_SOURCE[0]}" == "$0" ]]; then
  echo "Run this with 'source ./scripts/emulator-env.sh' so the variables stay in your shell." >&2
  exit 1
fi

_emu_port="${EMULATOR_PORT:-9297}"
case "$(uname -s)" in
  MINGW*|MSYS*|CYGWIN*) _emu_dir="$(cygpath -m "$USERPROFILE")/.aws/emulator/$_emu_port" ;;
  *) _emu_dir="$HOME/.aws/emulator/$_emu_port" ;;
esac

# Never let real credentials leak into a local run (or a local run into real AWS).
unset AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY AWS_SESSION_TOKEN AWS_PROFILE

export AWS_ENDPOINT_URL="https://127.0.0.1:$_emu_port"
export AWS_SHARED_CREDENTIALS_FILE="$_emu_dir/emulator_credentials"
export AWS_CONFIG_FILE="$_emu_dir/config"
export AWS_CA_BUNDLE="$_emu_dir/ca.pem"          # AWS CLI / Python / Go trust the emulator cert
export AWS_EC2_METADATA_DISABLED=true             # don't probe IMDS for credentials/region
export AWS_DISABLE_HOST_PREFIX_INJECTION=true     # e.g. no "data-" host prefixes on 127.0.0.1
export AWS_REGION=us-east-1
export AWS_DEFAULT_REGION=us-east-1
export EMULATOR_DIR="$_emu_dir"

if [[ ! -f "$AWS_SHARED_CREDENTIALS_FILE" ]]; then
  echo "warning: $AWS_SHARED_CREDENTIALS_FILE not found - is the emulator running? (./scripts/start-emulator.sh)" >&2
fi
echo "AWS Emulator environment set (endpoint $AWS_ENDPOINT_URL, real AWS credential variables unset)."
unset _emu_port _emu_dir
