package cn.iocoder.yudao.module.karaoke.framework;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** 统一点歌层配置（moozu.karaoke.*） */
@Component
@ConfigurationProperties(prefix = "moozu.karaoke")
@Data
public class KaraokeProperties {

    /**
     * 播放盒密钥派生用的云端主密钥（为空则拒绝所有播放盒请求，失败关闭）。
     * 设备密钥 = HMAC-SHA256(主密钥, "karaoke-device|租户|门店|设备编号|版本")，库里不存设备密钥。
     * 生产由密钥管理服务注入；主密钥轮换 = 所有播放盒重新领取密钥（TODO：双主密钥过渡期）。
     */
    private String deviceMasterKey;

    /**
     * 写进播放盒登记二维码的云端地址（播放盒在门店内网访问云端用的地址，如 https://api.example.com）。
     * 为空时用本次请求的地址（经反向代理时可能是内网地址，管理后台页面可以改后重新生成二维码）。
     */
    private String deviceBaseUrl;

    /** 播放盒签名时间戳允许的偏差（毫秒） */
    private long signatureSkewMs = 300_000;

    /** 已点队列上限（待播 + 正在播放） */
    private int maxQueueSize = 200;

    /** 拉指令长轮询的最长等待（毫秒）；播放盒传的 waitMs 超过按此截断 */
    private long longPollMaxMs = 20_000;

    /** 长轮询检查间隔（毫秒） */
    private long longPollIntervalMs = 200;

}
