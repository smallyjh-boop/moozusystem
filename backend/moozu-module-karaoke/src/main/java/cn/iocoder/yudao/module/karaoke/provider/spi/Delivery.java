package cn.iocoder.yudao.module.karaoke.provider.spi;

/**
 * 指令由谁执行（适配器在校验能力之后返回）。
 */
public enum Delivery {
    /** A 模式：云端写入队列镜像并生成指令，由自有播放盒拉取执行；播放盒回报的队列快照即确认 */
    PLAYER_BOX,
    /** B 模式：适配器已把指令同步转给原厂系统；队列以原厂为准，云端镜像以原厂回报为准 */
    VENDOR
}
