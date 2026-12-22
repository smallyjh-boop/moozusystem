# watch-shell：技师手表外壳 App（Android，Kotlin）

方案见 `docs/watch-app-plan.md`。外壳只做一件事：全屏打开技师端"手表版"页面（`frontend/miniapp` 的 `pages-tech/watch`），
并补上浏览器做不到的手表能力。页面逻辑（我的钟、长按开始 / 结束、加钟二维码、轮询与振动去重）全在网页里。

外壳提供：
- 全屏 WebView 打开配置的地址；左上角连点 5 下进入设置页；返回键不退出；
- 设置页：输入或扫码（zxing 嵌入式，不依赖 Google Play 服务；没有摄像头的手表不显示扫码按钮）填地址、圆屏、始终常亮；
  申请电池优化白名单、"显示在其他应用上层"（开机后自动打开页面需要）；
- 开机自启（`BOOT_COMPLETED`）；前台服务 + 常驻通知保活；部分唤醒锁 + 每 15 秒让页面立即查一次"我的钟"，
  AlarmManager 每分钟兜底唤醒（进程被杀后重新拉起服务）；
- JS 桥 `MoozuWatch.vibrate(ms)`（50 ms–5 s；熄屏时同时点亮屏幕 10 秒）、`MoozuWatch.keepScreenOn(bool)`
  （页面在有钟时传 true、空闲时传 false；设置里勾"始终常亮"则一直亮）；
- 主页面加载失败时显示"网络断开，正在重连"，每 5 秒或网络恢复时自动重试（页面已打开后接口不通由页面自己提示）。

要求：minSdk 26（Android 8.0），compileSdk / targetSdk 36，不依赖 Google Play 服务。

## 编译

需要 JDK 17+（本机用 JDK 21）和 Android SDK（platform 36、build-tools）。本机没有 Android Studio 时：

```bash
# 1. 下载命令行工具到自己的目录（不要装到 /opt）
SDK=$HOME/android-sdk; mkdir -p $SDK/cmdline-tools && cd /tmp
curl -LO https://dl.google.com/android/repository/commandlinetools-linux-17093898_latest.zip
unzip -q commandlinetools-linux-*_latest.zip -d $SDK/cmdline-tools && mv $SDK/cmdline-tools/cmdline-tools $SDK/cmdline-tools/latest
$SDK/cmdline-tools/latest/bin/sdkmanager --sdk_root=$SDK "platforms;android-36" "build-tools;36.1.0" "platform-tools"
# 2. 编译（首次会自动下载 Gradle 8.14.3 与依赖；也可用本机 /opt/gradle-8.14.3/bin/gradle 代替 ./gradlew）
cd watch-shell
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 ANDROID_HOME=$SDK
./gradlew testDebugUnitTest assembleDebug          # APK：app/build/outputs/apk/debug/app-debug.apk（不提交）
./gradlew assembleDebug -PwatchUrl=http://192.168.1.10:48098/   # 可选：把默认地址编进 App，装好不用再设置
```

正式发版前需要换成自己的签名（`signingConfigs`）再 `assembleRelease`，第一版先用 debug 包试点。

## 安装与首次设置（单只）

```bash
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
```

首次打开 App 自动进入设置页：
1. 填手表版页面地址（门店服务器上 H5 的地址，只填服务器根地址会自动补 `#/pages-tech/watch`；省略 `http://` 会自动补）；
   也可以点"扫码填地址"扫一张内容是地址的二维码；
2. 圆形屏幕的手表勾"圆形屏幕"（页面内容缩到中间安全区）；
3. 点"加入电池优化白名单"、"允许开机自动打开"，按系统提示允许；
4. 点"保存并打开"，用技师账号密码登录一次。之后一直保持登录（访问令牌过期自动用刷新令牌续期；刷新令牌 30 天有效，
   超过 30 天没用或后台改了密码才需要重新登录）。

之后要改设置：在手表主界面左上角 3 秒内连点 5 下。

## 门店断网

不用设置。技师登录后页面会把店内网关的离线入口存进外壳；断网时页面自动转到网关的"我的钟"，恢复后自动返回。
手表在断网时重启，外壳打不开原页面，也会直接打开离线入口。手表要连员工专用 Wi-Fi，不要连顾客 Wi-Fi。

## 批量装机

把手表都用 USB 连上（或 `adb connect <ip>:5555` 无线调试），然后：

```bash
scripts/provision.sh http://192.168.1.10:48098/                 # 方屏
scripts/provision.sh http://192.168.1.10:48098/ app-debug.apk --round   # 圆屏
```

脚本对每只设备：安装（`-g` 授予运行时权限）→ 加入电池优化白名单（`dumpsys deviceidle whitelist +com.moozu.watchshell`）→
允许"显示在其他应用上层"（`appops set ... SYSTEM_ALERT_WINDOW allow`）→ 授予通知权限 → 带地址打开设置页自动保存并进入手表页。
等价的单条命令：

```bash
adb shell am start -n com.moozu.watchshell/.SettingsActivity --es url http://192.168.1.10:48098/ --ez round false [--ez always_on true]
```

最后每只手表登录一次技师账号。

## 测试

- 单元测试：`./gradlew testDebugUnitTest`（`WatchConfigTest`：地址校验 / 补全、圆屏参数、振动时长限制）；
  页面侧的事件去重测试在 `frontend/miniapp`（`pnpm test:watch`），整套手表页流程冒烟 `frontend/miniapp/smoke/watch-smoke.cjs`。
- 本机没有模拟器，外壳的保活、开机自启、熄屏振动只能在样机上验证（见 `docs/HANDOVER.md` 的样机验证清单）。
