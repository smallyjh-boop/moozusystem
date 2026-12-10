package cn.iocoder.yudao.module.karaoke.provider.spi;

/**
 * 包房的点歌方式（同一家店可以混用，按包房配置）。
 */
public enum ProviderMode {

    /** A：自有播放盒 + 授权曲库（全民K歌 IOT 开放平台、KaraFun 等）。队列以播放盒本地为准，云端中继指令并镜像 */
    A_PLAYER_BOX,
    /** B：原厂点歌机适配（视易K米、雷石等）。指令由适配器转给原厂系统，队列以原厂点歌机为准 */
    B_VENDOR_ADAPTER,
    /** C：跳转原厂点歌（兜底）。我们只给出跳转链接 / 二维码内容，不接管队列 */
    C_REDIRECT

}
