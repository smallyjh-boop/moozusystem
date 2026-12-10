# playerbox-shell：包房点歌播放盒外壳 App（Android，Kotlin）

播放盒核心（`playerbox/`：本地队列、按指令 ID 去重、按 seq 执行、resync 重建、快照回报、断网缓冲、指数退避、设备签名）
的 Android 外壳。核心行为一行不改，外壳只负责：设置与密钥保管、前台服务里跑同步循环、把队列状态变成播放动作、大屏界面、遥控器。

要求：minSdk 26（Android 8.0），compileSdk / targetSdk 36，不依赖 Google Play 服务；横屏；电视盒（Leanback）和普通安卓大屏都能装。

## 核心怎么引入

`app/build.gradle.kts` 里 `sourceSets["main"].kotlin.srcDir("../../playerbox/src/main/kotlin")`——**源码直接编进 App**。
理由：核心是纯 Kotlin + org.json（Android 系统自带），源码引入不需要先 `mvn install`、不用发布私有 Maven、不用把 org.json
改成 compileOnly；改核心后 App 下次编译自动带上，核心的 `mvn test` 仍是它的权威测试。代价是外壳和核心的 Kotlin 编译器版本不同
（外壳 2.2.21，核心 Maven 2.4.21），核心只用基础语法，目前没有问题。

## 结构

| 文件 | 内容 |
|---|---|
| `BoxConfig.kt` | 设置模型与校验（云端地址规范化、租户 / 门店 ID、设备编号、64 位十六进制密钥、媒体地址模板、占位时长、包房号）、登记二维码解析（`moozubox://bind?...` 或 JSON） |
| `Playback.kt` | `PlaybackPlanner`（队列状态变化 → 播放动作）、`CommandTap`（记下"重唱"指令：REPLAY 不改状态）、`PlaybackDriver` 接口、`PlaceholderDriver`（占位计时，暂停不计时） |
| `BoxEngine.kt` | 运行逻辑（不依赖 Android）：同步线程跑核心 `SyncLoop`，播放线程 `tick()` 推进播放、唱完本地切歌并立即回报；遥控器 `RemoteKeys`、隐藏手势 `SecretGesture` |
| `AndroidDriver.kt` | 系统自带 MediaPlayer 播放（不引 media3 / ExoPlayer，APK 约 2.6 MB，主要是 zxing 扫码）；无地址或打不开退回占位计时 |
| `BoxService.kt` | 前台服务（specialUse）+ 部分唤醒锁 + 网络恢复立即同步 + AlarmManager 每分钟兜底；开机自启 `BootReceiver` |
| `PlayerActivity.kt` | 大屏：当前歌曲、下一首、已点数量、包房号、联网状态、原唱 / 伴唱、音调、进度 |
| `SettingsActivity.kt` / `BoxPrefs.kt` | 设置页（遥控器方向键可逐项操作，可扫码）；密钥用 Android Keystore AES-GCM 加密后存，不回显 |

**曲目地址**：拉取 / 队列里的条目带可空的 `mediaUrl`、`durationSec`（D1，曲库适配器提供；模拟曲库只给时长）。
外壳取媒体顺序：条目自带 `mediaUrl`（http/https）→ 设置里的"曲库媒体地址模板"（如 `http://192.168.1.20/songs/{provider}/{songId}.mp4`）
→ "正在播放：歌名 – 歌手"占位画面，按条目 `durationSec` 计时（没有则用"占位播放时长"），结束后本地切歌并回报；媒体打不开同样退回占位。

**停用 / 密钥失效**：云端返回 `1_108_003_004`（已停用）或 `1_108_003_005`（设备不存在 / 密钥不对，如已轮换）时停止同步和播放，
大屏显示"设备已停用，请联系管理员重新绑定"，不再退避重试；管理员在后台"点歌 → 播放盒"轮换密钥出新二维码，设置页扫码保存即恢复。
时间戳偏差 / 重放（`1_108_003_000`）仍按断网处理退避重试。

**重启同步**：设置保存后重启服务，`EngineRunner` 在单独线程里先停旧引擎（关闭旧核心：迟到的拉取结果不再写状态文件；断开长轮询），
等旧同步线程退出后才建新核心和新引擎。

**播放动作**：切歌 / 开唱 = 当前歌曲换了；暂停 / 继续 = paused 变化；原唱 / 伴唱 = vocal 变化（媒体有 2 条以上音轨时第 1 条原唱、
第 2 条伴唱，否则只回报状态）；升降调 = pitch 变化（`PlaybackParams.setPitch`）；重唱 = 收到 REPLAY 指令（`CommandTap`）或遥控器左键。

**遥控器**：确认 / 播放暂停键 = 暂停 / 继续，右 / 下一曲 = 切歌，左 / 上一曲 = 重唱，下 = 原唱 / 伴唱，频道 +/- = 升降调；
返回键不退出。**进设置**：3 秒内连按 5 次"上"、长按菜单键、遥控器"设置"键，或触屏连点左上角 5 次。

## 编译

需要 JDK 17+（本机用 JDK 21）和 Android SDK（platform 36、build-tools；AGP 会自动补装 build-tools 35）。SDK 安装同 `watch-shell/README.md`
（下载命令行工具到自己的目录，如 `$HOME/android-sdk`，不要装到 /opt）：

```bash
cd playerbox-shell
echo "sdk.dir=$HOME/android-sdk" > local.properties     # 不提交
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 ANDROID_HOME=$HOME/android-sdk
./gradlew testDebugUnitTest assembleDebug        # APK：app/build/outputs/apk/debug/app-debug.apk（不提交）
./gradlew assembleDebug -PboxBaseUrl=http://192.168.1.10:48080   # 可选：预置云端地址
```

正式发版前换成自己的签名（`signingConfigs`）再 `assembleRelease`。

## 登记设备、拿密钥

后台（门店管理员）登记播放盒，返回设备编号和密钥（密钥只返回一次，轮换用 `/karaoke/device/rotate-key`）：

```bash
POST /admin-api/karaoke/device/register   {"roomId": <包房 ID>, "deviceCode": "BOX-V301"}   # 请求头带 tenant-id、store-id
→ {"deviceCode": "BOX-V301", "secret": "<64 位十六进制>", ...}
```

包房要先绑定 A 模式点歌源（`/karaoke/room/bind`，`mode=A_PLAYER_BOX`）。登记 / 轮换接口直接返回登记二维码内容 `bindUri`，
管理后台"点歌 → 播放盒"页面登记后直接显示二维码（只显示一次）；也可手工拼（或直接手填设置页）：

```
moozubox://bind?base=http://192.168.1.10:48080&tenant=<租户>&store=<门店>&device=BOX-V301&secret=<密钥>&room=V301
```

或 JSON：`{"base":"http://...","tenant":12,"store":34,"deviceCode":"BOX-V301","secret":"...","room":"V301"}`。

## 安装与首次设置（单台）

```bash
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
```

首次打开自动进入设置页：扫登记二维码（有摄像头时）或逐项填写 → "保存并开始"。再点"加入电池优化白名单""允许开机自动打开"。

## 批量装机

准备清单 CSV（含密钥，用完删除，不要提交）：

```
# adb 序列号或 ip:5555,登记二维码内容,包房号
192.168.1.51:5555,moozubox://bind?base=http://192.168.1.10:48080&tenant=12&store=34&device=BOX-V301&secret=<64位>,V301
```

```bash
scripts/provision.sh boxes.csv [apk 路径]
```

对每台：安装（`-g`）→ 电池优化白名单 → 允许悬浮窗（开机自动打开界面）→ 通知权限 → `am start ... --es bind <内容> --es room <包房号>`
写入并直接进入播放界面。

## 测试

- 单元测试 `./gradlew testDebugUnitTest`：`BoxConfigTest`（设置校验、地址规范化、媒体地址模板、二维码解析）、
  `PlaybackTest`（状态 → 播放动作映射、遥控器映射、隐藏手势、占位计时与暂停、内存云端下的全链路：点歌 / 暂停 / 继续 / 重唱只一次 /
  原唱 / 切歌 / 唱完本地切歌回报 / 断网照常唱且重连后补齐；按曲目时长占位计时；被停用后停止同步与播放；
  重启服务时新引擎等旧同步线程退出后才创建、旧核心不写回）。
- 端到端（可选，连真实后端）：外壳运行逻辑跑在本机 JVM，造数据同 `karaoke_e2e.py`，点两首、云端切歌、重唱、本地唱完切歌并回报：

```bash
PLATFORM_DB=moozu_c4 PLATFORM_PORT=48088 backend/scripts/e2e/start_platform_server.sh   # 另起实例
MOOZU_BOX_E2E_BASE=http://127.0.0.1:48088 ./gradlew testDebugUnitTest --tests '*BackendE2eTest*'
```

- 本机没有模拟器和真机：保活、开机自启、MediaPlayer 播放 / 音轨切换 / 升降调、遥控器按键只能在样机上验证（见 `docs/HANDOVER.md`）。
