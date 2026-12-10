package cn.iocoder.yudao.module.karaoke.provider.vendor;

import cn.iocoder.yudao.module.karaoke.provider.spi.AbstractKaraokeProvider;
import cn.iocoder.yudao.module.karaoke.provider.spi.Capability;
import cn.iocoder.yudao.module.karaoke.provider.spi.ProviderMode;
import org.springframework.stereotype.Component;

import java.util.EnumSet;
import java.util.Set;

/**
 * 全民K歌 IOT 开放平台（A 模式：自有播放盒 + 授权曲库）—— 骨架，尚未实现。
 *
 * TODO（拿到开放平台文档与测试 appid 后实现）：
 * <ul>
 *     <li>鉴权：appid / appkey 换取访问令牌（令牌缓存与刷新；密钥走密钥管理，不进包房绑定配置）</li>
 *     <li>设备：播放盒设备号注册 / 激活（是否按设备计费、是否限制同时在线数）</li>
 *     <li>SEARCH / SONG_DETAIL：搜索接口（是否支持拼音首字母、歌手、分类、榜单）、歌曲详情（时长、是否有伴唱、是否可打分）</li>
 *     <li>播放：播放盒拿播放地址（带时效签名？是否需要设备侧 SDK 解密），原唱/伴唱是否双音轨、升降调是否 SDK 内实现</li>
 *     <li>SCORE：打分由 SDK 产生，回传口径（满分值、是否分句）；在这里换算成 0–100</li>
 *     <li>版权上报：每首点唱是否需要上报播放记录（对应我们的点歌记录 moozu_karaoke_play_record）</li>
 * </ul>
 * 实现后在 {@link #capabilities()} 里逐项声明，并让 KaraokeProviderContractTest 的子类跑通。
 */
@Component
public class QmkgIotProvider extends AbstractKaraokeProvider {

    public static final String CODE = "QMKG_IOT";

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public String displayName() {
        return "全民K歌 IOT（未实现）";
    }

    @Override
    public Set<ProviderMode> modes() {
        return EnumSet.of(ProviderMode.A_PLAYER_BOX);
    }

    @Override
    public Set<Capability> capabilities() {
        return EnumSet.noneOf(Capability.class);
    }

}
