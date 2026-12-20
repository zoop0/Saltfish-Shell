#!/system/bin/sh
set -eu
[ "$(id -u)" = "0" ] || exit 10
MODULE_DIR="/data/adb/modules/saltfish_shell_autostart"
rm -rf "$MODULE_DIR"
[ ! -e "$MODULE_DIR" ]
