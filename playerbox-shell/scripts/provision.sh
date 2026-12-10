#!/usr/bin/env bash
# 批量装机：给 adb 连接的播放盒安装外壳 App、授权、写入登记信息并打开播放界面。
# 用法：scripts/provision.sh <设备清单 CSV> [apk 路径]
#   CSV 每行：adb 序列号或 ip:5555,登记二维码内容,包房号     （# 开头为注释）
#   例：192.168.1.51:5555,moozubox://bind?base=http://192.168.1.10:48080&tenant=12&store=34&device=BOX-V301&secret=<64位>,V301
#   登记二维码内容 = 后台登记播放盒（POST /admin-api/karaoke/device/register）返回的设备编号 + 密钥拼成的链接，见 README。
# 清单里有密钥：用完删除或妥善保管，不要提交到仓库。
set -euo pipefail
LIST="${1:?用法：provision.sh <设备清单 CSV> [apk 路径]}"
APK="${2:-$(dirname "$0")/../app/build/outputs/apk/debug/app-debug.apk}"
PKG=com.moozu.boxshell
[ -f "$APK" ] || { echo "找不到 APK：$APK（先 ./gradlew assembleDebug）" >&2; exit 1; }

while IFS=, read -r SERIAL BIND ROOM; do
  [ -z "${SERIAL// }" ] && continue
  case "$SERIAL" in \#*) continue ;; esac
  echo "== $SERIAL（包房 ${ROOM:-未填}）"
  case "$SERIAL" in *:*) adb connect "$SERIAL" >/dev/null || true ;; esac
  adb -s "$SERIAL" install -r -g "$APK"                                         # -g：授予运行时权限（通知、相机）
  adb -s "$SERIAL" shell dumpsys deviceidle whitelist +$PKG >/dev/null           # 电池优化白名单
  adb -s "$SERIAL" shell appops set $PKG SYSTEM_ALERT_WINDOW allow               # 开机后自动打开播放界面
  adb -s "$SERIAL" shell appops set $PKG RUN_ANY_IN_BACKGROUND allow || true     # 部分系统的后台限制
  adb -s "$SERIAL" shell pm grant $PKG android.permission.POST_NOTIFICATIONS 2>/dev/null || true
  # 登记信息经 am start 参数写入（单引号防止 & 被设备端 shell 解析）
  adb -s "$SERIAL" shell "am start -n $PKG/.SettingsActivity --es bind '$BIND' --es room '${ROOM}'"
done < "$LIST"
echo "完成：每台大屏应显示包房号和\"已连接\"。"
