# 播放盒 Android App 外壳（已实现：见仓库根目录 `playerbox-shell/`，以下为当初的计划，留作对照）

计划结构（Gradle，Android Gradle Plugin，minSdk 26）：

```
android/
├── settings.gradle.kts          include(":app")；核心库以 includeBuild("..") 或发布到私有 Maven 后依赖
├── app/
│   ├── build.gradle.kts         依赖 moozu:playerbox-core；org.json 用系统自带（核心库的 org.json 改为 compileOnly）
│   └── src/main/
│       ├── AndroidManifest.xml  INTERNET、FOREGROUND_SERVICE、RECEIVE_BOOT_COMPLETED；开机自启
│       └── kotlin/moozu/playerbox/app/
│           ├── PlayerBoxService.kt   前台服务：持有 PlayerBoxCore（FileStorage = filesDir/box.json）+ SyncLoop（后台线程）
│           ├── PlayerActivity.kt     全屏播放界面：ExoPlayer / 厂商 SDK 播放 nowPlaying，唱完调用 core.songFinished()
│           ├── RemoteKeys.kt         遥控器按键 → core.local("PAUSE" / "NEXT" / ...)
│           ├── Provisioning.kt       首次开机扫码绑定：写入 tenant / store / deviceCode / secret（EncryptedSharedPreferences）
│           └── Ota.kt                设备通道 firmware 期望 → 下载、校验 sha256、PackageInstaller 静默安装（需设备管理员 / 系统签名）
```

要点：
- 网络恢复监听（ConnectivityManager.NetworkCallback）触发立即同步，不等退避。
- 曲库播放由各点歌源 SDK 提供（全民K歌 / WeSing / KaraFun / 视易），核心库只管队列。
- 密钥只放 Android Keystore 保护的存储；吊销后（1_131_000_001）停止同步并提示重新绑定。
