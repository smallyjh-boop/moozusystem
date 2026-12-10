package cn.iocoder.yudao.module.karaoke.provider.spi;

/**
 * C 模式跳转信息：顾客端打开链接或展示二维码，到原厂点歌页面点歌。
 *
 * @param url       跳转链接（已带包房参数）
 * @param qrContent 二维码内容（通常与 url 相同；原厂要求小程序码时为小程序路径）
 * @param hint      给顾客的提示文案
 */
public record RedirectInfo(String provider, String url, String qrContent, String hint) {
}
