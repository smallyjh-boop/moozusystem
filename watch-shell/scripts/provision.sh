#!/usr/bin/env bash
# 批量装机：给当前 adb 连接的每一只手表安装外壳 App、授权、写入手表版页面地址并打开。
# 用法：scripts/provision.sh <手表版页面地址> [apk 路径] [--round]
#   例：scripts/provision.sh http://192.168.1.10:48098/ app/build/outputs/apk/debug/app-debug.apk
# 只装一只：ANDROID_SERIAL=<序列号> scripts/provision.sh ...
set -euo pipefail
URL="${1:?用法：provision.sh <手表版页面地址> [apk 路径] [--round]}"
APK="${2:-$(dirname "$0")/../app/build/outputs/apk/debug/app-debug.apk}"
ROUND=false
for a in "$@"; do [ "$a" = "--round" ] && ROUND=true; done
[ "$APK" = "--round" ] && APK="$(dirname "$0")/../app/build/outputs/apk/debug/app-debug.apk"
PKG=com.moozu.watchshell

if [ -n "${ANDROID_SERIAL:-}" ]; then
  SERIALS="$ANDROID_SERIAL"
else
  SERIALS="$(adb devices | awk 'NR>1 && $2=="device" {print $1}')"
fi
[ -n "$SERIALS" ] || { echo "没有已连接的设备（adb devices）" >&2; exit 1; }

for s in $SERIALS; do
  echo "== $s"
  adb -s "$s" install -r -g "$APK"                                            # -g：授予运行时权限（通知、相机）
  adb -s "$s" shell dumpsys deviceidle whitelist +$PKG                        # 电池优化白名单（Doze 下保持网络与唤醒）
  adb -s "$s" shell appops set $PKG SYSTEM_ALERT_WINDOW allow                 # 开机后自动打开全屏页面
  adb -s "$s" shell appops set $PKG RUN_ANY_IN_BACKGROUND allow || true       # 部分系统的后台限制
  adb -s "$s" shell pm grant $PKG android.permission.POST_NOTIFICATIONS 2>/dev/null || true
  adb -s "$s" shell am start -n $PKG/.SettingsActivity --es url "$URL" --ez round $ROUND
done
echo "完成：在每只手表上用技师账号登录一次即可。"
