package cn.iocoder.yudao.module.karaoke.provider.spi;

import java.util.Map;

/**
 * 调用适配器时的上下文（门店级）：哪家店、哪个包房、哪个开台会话，以及该包房绑定的点歌源配置。
 *
 * @param sessionId 开台会话（搜索等与会话无关的调用可为空）
 * @param config    包房绑定里的点歌源配置（如原厂点歌机编号、跳转链接模板）；密钥不放这里，由适配器从密钥管理读取
 */
public record ProviderContext(Long storeId, Long roomId, Long sessionId, ProviderMode mode, Map<String, String> config) {

    public String configValue(String key) {
        return config == null ? null : config.get(key);
    }

}
