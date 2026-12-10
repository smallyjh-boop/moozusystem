package cn.iocoder.yudao.module.edge.framework;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/** 门店网关配置（moozu.edge.*） */
@Component
@ConfigurationProperties(prefix = "moozu.edge")
@Data
public class EdgeProperties {

    /** 租约有效期（毫秒）。网关每 ttl/3 续约一次；超过 ttl 未续约，云端收回租约 */
    private long leaseTtlMs = 30_000;

    /**
     * 网关签名共享密钥（POC 简化方案，所有网关共用）。为空则拒绝所有网关请求（失败关闭）。
     * 正式方案：一机一证（网关出厂/激活时签发设备证书，mTLS 双向认证，可吊销），不再用共享密钥。
     */
    private String sharedSecret;

    /** 网关签名时间戳允许的偏差（毫秒）；网关用"云端锚点 + 单调时钟"估算时间 */
    private long signatureSkewMs = 300_000;

    /** 受租约守卫的接口前缀（这些前缀下的 POST 都是门店写命令） */
    private List<String> guardedPathPrefixes = new ArrayList<>(List.of("/admin-api/trade/"));

}
