package cn.iocoder.yudao.module.karaoke.provider;

import cn.iocoder.yudao.module.karaoke.provider.spi.KaraokeProvider;
import org.springframework.stereotype.Component;

import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.karaoke.enums.KaraokeErrorCodes.PROVIDER_NOT_FOUND;

/** 适配器注册表：收集所有 {@link KaraokeProvider} Bean，按 code 查找（code 重复启动即失败） */
@Component
public class KaraokeProviderRegistry {

    private final Map<String, KaraokeProvider> providers;

    public KaraokeProviderRegistry(List<KaraokeProvider> beans) {
        Map<String, KaraokeProvider> map = new LinkedHashMap<>();
        for (KaraokeProvider p : beans) {
            if (map.put(p.code(), p) != null) {
                throw new IllegalStateException("点歌源编码重复：" + p.code());
            }
        }
        this.providers = Collections.unmodifiableMap(map);
    }

    public KaraokeProvider get(String code) {
        KaraokeProvider p = code == null ? null : providers.get(code);
        if (p == null) {
            throw exception(PROVIDER_NOT_FOUND, code);
        }
        return p;
    }

    public Collection<KaraokeProvider> all() {
        return providers.values();
    }

}
