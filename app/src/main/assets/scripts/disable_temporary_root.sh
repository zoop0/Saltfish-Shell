#!/system/bin/sh
set -eu
[ "$(id -u)" = "0" ] || exit 10
KSUD="$1"
APP_UID="$2"
[ -x "$KSUD" ] || exit 11
STATUS="$("$KSUD" temporary-root status "$APP_UID" 2>/dev/null || true)"
case "$STATUS" in
  timed|boot) ;;
  *) exit 12 ;;
esac
MODULE_DIR="/data/adb/modules/saltfish_shell_autostart"
rm -rf "$MODULE_DIR"
[ ! -e "$MODULE_DIR" ]
