#!/bin/bash
# LLDroid: execute an Android host command with the user's root/Shizuku grants.
# The bridge lives in the LLDroid app process; this script only forwards argv.
set -u

port="${LLDROID_PRIV_PORT:-}"
token="${LLDROID_PRIV_TOKEN:-}"
session="${LLDROID_SESSION_ID:-}"

if [ -z "$port" ] || [ -z "$token" ]; then
  echo "lldroid-priv: root/Shizuku bridge is not available in this session" >&2
  exit 126
fi
if [ "$#" -eq 0 ]; then
  echo "usage: lldroid-priv <android-command> [args...]" >&2
  exit 2
fi

nonce="$(od -An -N8 -tx1 /dev/urandom | tr -d ' \n')"
if [ -z "$nonce" ]; then
  echo "lldroid-priv: cannot generate request nonce" >&2
  exit 126
fi

if ! exec 3<>"/dev/tcp/127.0.0.1/$port"; then
  echo "lldroid-priv: cannot connect to the LLDroid bridge" >&2
  exit 126
fi

printf '%s\0' "$token" "$nonce" "$session" "$#" "$@" >&3

while IFS= read -r line <&3; do
  case "$line" in
    "__LLDROID_EXIT__${nonce}:"*)
      code="${line##*:}"
      exec 3>&-
      exit "${code:-1}"
      ;;
    *)
      printf '%s\n' "$line"
      ;;
  esac
done

exec 3>&-
echo "lldroid-priv: bridge closed without an exit status" >&2
exit 125
