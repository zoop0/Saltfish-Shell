#!/system/bin/sh
set -eu
[ "$(id -u)" = "0" ] || exit 10
APP_ID="$1"
KSUD="$2"
APP_UID="$3"
[ -x "$KSUD" ] || exit 11
STATUS="$("$KSUD" temporary-root status "$APP_UID" 2>/dev/null || true)"
case "$STATUS" in
  timed|boot) ;;
  *) exit 12 ;;
esac
MODULE_DIR="/data/adb/modules/saltfish_shell_autostart"
mkdir -p "$MODULE_DIR"
rm -f "$MODULE_DIR/disable" "$MODULE_DIR/remove"
printf '%s\n' \
  'id=saltfish_shell_autostart' \
  'name=Saltfish Shell Boot Startup' \
  'version=1.0' \
  'versionCode=1' \
  'author=Saltfish Shell' \
  'description=Launch Saltfish Shell after system boot' > "$MODULE_DIR/module.prop"
printf '%s\n' \
  '#!/system/bin/sh' \
  '# Saltfish Shell dedicated boot launcher' \
  "APP_ID='$APP_ID'" \
  '(' \
  'i=0' \
  'while [ "$(getprop sys.boot_completed)" != "1" ] && [ "$i" -lt 60 ]; do sleep 2; i=$((i + 1)); done' \
  'sleep 5' \
  'USER_ID="$(am get-current-user 2>/dev/null || echo 0)"' \
  'if pm path "$APP_ID" >/dev/null 2>&1; then am start --user "$USER_ID" -n "$APP_ID/.ui.MainActivity" >/dev/null 2>&1; fi' \
  ') >/dev/null 2>&1 &' > "$MODULE_DIR/service.sh"
chmod 0644 "$MODULE_DIR/module.prop"
chmod 0755 "$MODULE_DIR/service.sh"
touch "$MODULE_DIR/skip_mount"
test -s "$MODULE_DIR/module.prop"
test -x "$MODULE_DIR/service.sh"
[ ! -e "$MODULE_DIR/disable" ] && [ ! -e "$MODULE_DIR/remove" ]
