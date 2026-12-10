package cn.iocoder.yudao.module.karaoke.provider.vendor;

import cn.iocoder.yudao.module.karaoke.provider.spi.AbstractKaraokeProvider;
import cn.iocoder.yudao.module.karaoke.provider.spi.Capability;
import cn.iocoder.yudao.module.karaoke.provider.spi.ProviderMode;
import org.springframework.stereotype.Component;

import java.util.EnumSet;
import java.util.Set;

/**
 * KaraFun（A 模式，海外门店的授权曲库）—— 骨架，尚未实现。
 *
 * TODO（拿到 KaraFun Business / 合作伙伴 API 文档与测试账号后实现）：
 * <ul>
 *     <li>授权模式：按门店 / 按包房订阅，是否允许第三方播放盒（还是只能用 KaraFun 自己的播放器 + Remote 协议）</li>
 *     <li>SEARCH / SONG_DETAIL：目录接口、语言与地区可用性（泰国等地区曲库差异）</li>
 *     <li>如只能用 KaraFun 播放器：适配器改走 B 模式（KaraFun Remote / Session API 控制队列），queueOperation 返回 VENDOR</li>
 *     <li>人声开关（KaraFun 有分轨人声音量）、升降调、打分（KaraFun 是否提供打分）</li>
 * </ul>
 */
@Component
public class KaraFunProvider extends AbstractKaraokeProvider {

    public static final String CODE = "KARAFUN";

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public String displayName() {
        return "KaraFun（未实现）";
    }

    @Override
    public Set<ProviderMode> modes() {
        return EnumSet.of(ProviderMode.A_PLAYER_BOX, ProviderMode.B_VENDOR_ADAPTER);
    }

    @Override
    public Set<Capability> capabilities() {
        return EnumSet.noneOf(Capability.class);
    }

}
