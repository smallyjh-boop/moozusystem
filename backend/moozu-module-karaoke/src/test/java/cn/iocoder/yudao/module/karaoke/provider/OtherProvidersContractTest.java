package cn.iocoder.yudao.module.karaoke.provider;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.karaoke.enums.KaraokeErrorCodes;
import cn.iocoder.yudao.module.karaoke.provider.redirect.RedirectProvider;
import cn.iocoder.yudao.module.karaoke.provider.spi.KaraokeProvider;
import cn.iocoder.yudao.module.karaoke.provider.spi.ProviderContext;
import cn.iocoder.yudao.module.karaoke.provider.spi.ProviderMode;
import cn.iocoder.yudao.module.karaoke.provider.vendor.KaraFunProvider;
import cn.iocoder.yudao.module.karaoke.provider.vendor.QmkgIotProvider;
import cn.iocoder.yudao.module.karaoke.provider.vendor.ShiyiKmiProvider;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 跳转适配器与三个待实现骨架也必须通过契约（骨架未声明任何能力，所有调用都要明确报错） */
class OtherProvidersContractTest {

    @Nested
    class Redirect extends KaraokeProviderContractTest {
        private final RedirectProvider provider = new RedirectProvider();

        @Override
        protected KaraokeProvider provider() {
            return provider;
        }

        @Override
        protected ProviderContext context() {
            return new ProviderContext(10L, 20L, 30L, ProviderMode.C_REDIRECT,
                    Map.of("url", "https://vendor.example.com/k?store={storeId}&room={roomId}&s={sessionId}"));
        }

        @Test
        void fillsPlaceholdersAndValidatesConfig() {
            assertEquals("https://vendor.example.com/k?store=10&room=20&s=30", provider.redirect(context()).url());
            ServiceException e = assertThrows(ServiceException.class, () -> provider.redirect(
                    new ProviderContext(1L, 2L, 3L, ProviderMode.C_REDIRECT, Map.of("url", "http://insecure"))));
            assertEquals(KaraokeErrorCodes.PROVIDER_CONFIG_INVALID.getCode(), e.getCode());
        }
    }

    @Nested
    class Qmkg extends KaraokeProviderContractTest {
        @Override
        protected KaraokeProvider provider() {
            return new QmkgIotProvider();
        }
    }

    @Nested
    class KaraFun extends KaraokeProviderContractTest {
        @Override
        protected KaraokeProvider provider() {
            return new KaraFunProvider();
        }
    }

    @Nested
    class ShiyiKmi extends KaraokeProviderContractTest {
        @Override
        protected KaraokeProvider provider() {
            return new ShiyiKmiProvider();
        }
    }

    @Test
    void registryRejectsDuplicateCodes() {
        assertThrows(IllegalStateException.class,
                () -> new KaraokeProviderRegistry(List.of(new RedirectProvider(), new RedirectProvider())));
        KaraokeProviderRegistry registry = new KaraokeProviderRegistry(List.of(new RedirectProvider()));
        ServiceException e = assertThrows(ServiceException.class, () -> registry.get("NOPE"));
        assertEquals(KaraokeErrorCodes.PROVIDER_NOT_FOUND.getCode(), e.getCode());
    }

}
