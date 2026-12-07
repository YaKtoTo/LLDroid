#!/bin/bash
# LLDroid sudo wrapper.
#
# Guest commands use the real sudo (inside PRoot the process is already fake
# root). Android host commands (pm/am/settings/... or /system, /data paths)
# are forwarded to the root/Shizuku bridge via lldroid-priv.
set -u

args=("$@")
idx=0
while [ "$idx" -lt "${#args[@]}" ]; do
  case "${args[$idx]}" in
    -u|--user|-g|--group|-p|--prompt|-C|--close-from|-h|--host|-r|--role|-t|--type)
      idx=$((idx + 2))
      ;;
    -E|--preserve-env|-H|--set-home|-n|--non-interactive|-S|--stdin|-b|--background|-k|--reset-timestamp|-K|--remove-timestamp|-V|--version|-l|--list|-v|--validate)
      idx=$((idx + 1))
      ;;
    --)
      idx=$((idx + 1))
      break
      ;;
    -*)
      idx=$((idx + 1))
      ;;
    *)
      break
      ;;
  esac
done

cmd="${args[$idx]:-}"
if [ -z "$cmd" ]; then
  exec /usr/bin/sudo "$@"
fi

case "$cmd" in
  /system/*|/vendor/*|/data/*|/apex/*)
    exec /usr/local/bin/lldroid-priv "${args[@]:$idx}"
    ;;
esac

if command -v "$cmd" >/dev/null 2>&1; then
  exec /usr/bin/sudo "$@"
fi

exec /usr/local/bin/lldroid-priv "${args[@]:$idx}"
