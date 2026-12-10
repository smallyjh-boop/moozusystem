package cn.iocoder.yudao.module.karaoke.provider.vendor;

import cn.iocoder.yudao.module.karaoke.provider.spi.AbstractKaraokeProvider;
import cn.iocoder.yudao.module.karaoke.provider.spi.Capability;
import cn.iocoder.yudao.module.karaoke.provider.spi.ProviderMode;
import org.springframework.stereotype.Component;

import java.util.EnumSet;
import java.util.Set;

/**
 * 视易K米 原厂点歌机（B 模式：适配原厂点歌机）—— 骨架，尚未实现。雷石等同类厂商照此再写一个适配器。
 *
 * TODO（拿到视易开放接口文档 / 门店服务器协议与测试环境后实现）：
 * <ul>
 *     <li>接入点：云端开放接口，还是只能走门店局域网内的点歌服务器（若是后者，适配器跑在门店网关 gateway-poc 里，云端经网关转发）</li>
 *     <li>包房映射：原厂包房号 / 机顶盒编号 ↔ 我们的 room_id（存包房绑定 config.vendorRoomNo）</li>
 *     <li>SEARCH / SONG_DETAIL：原厂曲库查询接口；QUEUE_ADD / TOP / REMOVE、NEXT / PAUSE / REPLAY / 原伴唱 / 升降调 的控制接口</li>
 *     <li>队列回报：原厂是否推送已点队列变化（回调 / 轮询）——B 模式云端镜像以原厂回报为准，queueOperation 返回 VENDOR</li>
 *     <li>打分：原厂评分口径与回传方式</li>
 *     <li>鉴权：门店授权码 / 签名方式；是否需要原厂为每家门店开通</li>
 * </ul>
 */
@Component
public class ShiyiKmiProvider extends AbstractKaraokeProvider {

    public static final String CODE = "SHIYI_KMI";

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public String displayName() {
        return "视易K米（未实现）";
    }

    @Override
    public Set<ProviderMode> modes() {
        return EnumSet.of(ProviderMode.B_VENDOR_ADAPTER);
    }

    @Override
    public Set<Capability> capabilities() {
        return EnumSet.noneOf(Capability.class);
    }

}
