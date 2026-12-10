# moozu 播放盒核心（Kotlin/JVM）+ 命令行模拟器

播放盒是 Android 设备；本机没有 Android SDK，所以先做**纯 Kotlin/JVM 核心库**（字节码 17，Android 直接复用）+ 命令行模拟器，Android App 外壳已做在 `playerbox-shell/`（`android/README.md` 为当初的计划）。协议见 `docs/device-protocol.md` 第 2 节（点歌层设备接口，以并行任务 J 的实现为准）。

| 包 | 内容 |
|---|---|
| `queue` | 点歌队列模型与状态机 `QueueReducer`（与云端点歌层逐条一致） |
| `core` | `PlayerBoxCore`：本地队列（以本地为准）、按 seq 顺序执行、按指令 ID 幂等、跳号等待补齐、resync、本地操作（唱完切歌、遥控器）、快照 + 回报序号（单调，重启后续上）、打分缓冲；`Storage`（文件存储原子改名） |
| `net` | `KaraokeDeviceApi` 接口、`HttpKaraokeDeviceApi`（HttpURLConnection，Android / JVM 通用）、`DeviceSigner`（一机一密钥签名，与后端 / Go 同一测试向量） |
| `sync` | `SyncLoop`：先回报 → 长轮询拉取 → 执行 → 回报 → 补发打分；断网时本地照常唱，指数退避 + 抖动重连，重连后补齐 |
| `sim` | `FakeKaraokeCloud`（内存版点歌层，测试与演示）、`Simulator` 命令行 |

## 测试与运行

```bash
cd playerbox
export JAVA_HOME=/usr/lib/jvm/java-25-openjdk-amd64
mvn -B test        # 状态机、幂等 / 乱序 / 缺口、resync、重启恢复、断网缓冲与重连补齐、换机、签名向量

mvn -B -q package -DskipTests dependency:copy-dependencies -DincludeScope=runtime
# 内存演示（开台、点歌、断网 5 秒、恢复）：
java -Dstdout.encoding=UTF-8 -cp "target/playerbox-core-0.1.0-SNAPSHOT.jar:target/dependency/*" \
  moozu.playerbox.sim.SimulatorKt --fake --song-seconds 3
# 连云端点歌层（设备在点歌层注册后拿到密钥）：
java -Dstdout.encoding=UTF-8 -cp "target/playerbox-core-0.1.0-SNAPSHOT.jar:target/dependency/*" \
  moozu.playerbox.sim.SimulatorKt --base http://127.0.0.1:48086 --tenant <租户> --store <门店> \
  --device <设备编号> --secret <密钥> --song-seconds 30 --state /tmp/box-v301.json
```

## 待主线合并后对齐

- 点歌层接口（路径、字段）以 J 合并的版本为准；目前按 J 工作树里的 `KaraokeDeviceApiController` / `KaraokeDeviceService` 实现。
- 播放盒设备注册统一到 `moozu_device`（吊销、在线、升级共用），见 `docs/device-protocol.md` 第 3 节。
- 接 NATS 后：订阅 `moozu/{租户}/{门店}/{设备}/event`（点歌指令 QoS 0，按 commandId 幂等），HTTP 长轮询保留为降级。
