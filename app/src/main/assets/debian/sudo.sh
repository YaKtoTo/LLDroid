#!/bin/bash
# LLDroid sudo wrapper.
#
# Guest commands use the real sudo (inside PRoot the process is already fake
# root). Android host commands (pm/am/settings/... or /system, /data paths)
# are forwarded to the root/Shizuku bridge via lldroid-priv.
#
# On 16 KB page-size devices the environment runs through qemu-user. PRoot
# does not emulate setgroups/setresuid for the emulator process, so the real
# sudo cannot start; LLDROID_SUDO_DIRECT=1 tells this wrapper to execute guest
# commands directly (the guest is already fake root).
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
  if [ "${LLDROID_SUDO_DIRECT:-0}" = "1" ]; then
    # qemu mode: sudo -v/-l/-k have nothing to manage without real sudo.
    case " ${args[*]} " in
      *" -l "*|*" --list "*) echo "LLDroid Debian (qemu fallback): commands run as fake root";;
    esac
    exit 0
  fi
  exec /usr/bin/sudo "$@"
fi

case "$cmd" in
  /system/*|/vendor/*|/data/*|/apex/*)
    exec /usr/local/bin/lldroid-priv "${args[@]:$idx}"
    ;;
esac

if [ "${LLDROID_SUDO_DIRECT:-0}" = "1" ]; then
  # qemu mode: PRoot cannot emulate setgroups/setresuid for the emulator
  # process, so the real sudo fails. The guest already runs as fake root.
  exec "${args[@]:$idx}"
fi

if command -v "$cmd" >/dev/null 2>&1; then
  exec /usr/bin/sudo "$@"
fi

exec /usr/local/bin/lldroid-priv "${args[@]:$idx}"
