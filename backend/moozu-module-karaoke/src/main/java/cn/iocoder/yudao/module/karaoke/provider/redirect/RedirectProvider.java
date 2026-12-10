package cn.iocoder.yudao.module.karaoke.provider.redirect;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.module.karaoke.provider.spi.*;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.karaoke.enums.KaraokeErrorCodes.PROVIDER_CONFIG_INVALID;

/**
 * C 模式（兜底）：跳转原厂点歌。我们不接管队列，只按包房绑定里的链接模板生成跳转链接 / 二维码内容。
 *
 * 包房绑定配置：
 * <pre>
 * url    必填，https 链接模板，可用占位符 {storeId} {roomId} {sessionId}，如 https://vendor.example/k?room={roomId}
 * qr     选填，二维码内容模板（原厂要求小程序路径时用），默认同 url
 * vendor 选填，原厂名称（提示文案用）
 * </pre>
 */
@Component
public class RedirectProvider extends AbstractKaraokeProvider {

    public static final String CODE = "REDIRECT";

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public String displayName() {
        return "跳转原厂点歌";
    }

    @Override
    public Set<ProviderMode> modes() {
        return EnumSet.of(ProviderMode.C_REDIRECT);
    }

    @Override
    public Set<Capability> capabilities() {
        return Collections.unmodifiableSet(EnumSet.of(Capability.REDIRECT));
    }

    /** 绑定时校验配置 */
    public static void validateConfig(java.util.Map<String, String> config) {
        String url = config == null ? null : config.get("url");
        if (StrUtil.isBlank(url) || !url.startsWith("https://")) {
            throw exception(PROVIDER_CONFIG_INVALID, "跳转模式必须配置 https 链接模板 url");
        }
        try {
            URI.create(fill(url, 1L, 1L, 1L));
        } catch (IllegalArgumentException e) {
            throw exception(PROVIDER_CONFIG_INVALID, "url 不是合法链接");
        }
    }

    @Override
    public RedirectInfo redirect(ProviderContext ctx) {
        require(Capability.REDIRECT);
        validateConfig(ctx.config());
        String url = fill(ctx.configValue("url"), ctx.storeId(), ctx.roomId(), ctx.sessionId());
        String qrTemplate = ctx.configValue("qr");
        String qr = StrUtil.isBlank(qrTemplate) ? url : fill(qrTemplate, ctx.storeId(), ctx.roomId(), ctx.sessionId());
        String vendor = StrUtil.blankToDefault(ctx.configValue("vendor"), "原厂");
        return new RedirectInfo(CODE, url, qr, "本包房使用" + vendor + "点歌系统，请扫码或打开链接点歌");
    }

    private static String fill(String template, Long storeId, Long roomId, Long sessionId) {
        return template.replace("{storeId}", String.valueOf(storeId))
                .replace("{roomId}", String.valueOf(roomId))
                .replace("{sessionId}", sessionId == null ? "" : String.valueOf(sessionId));
    }

}
