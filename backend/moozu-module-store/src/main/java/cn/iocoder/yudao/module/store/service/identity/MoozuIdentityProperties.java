package cn.iocoder.yudao.module.store.service.identity;

import jakarta.validation.constraints.NotEmpty;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 全局身份的加密配置。生产环境必须从密钥管理服务注入，不得写在配置文件里。
 */
@ConfigurationProperties(prefix = "moozu.identity")
@Validated
@Data
public class MoozuIdentityProperties {

    /** 手机号加密密钥（Base64 编码的 32 字节 AES-256 密钥） */
    @NotEmpty
    private String mobileAesKey;

    /** 盲索引密钥（Base64 编码，至少 32 字节） */
    @NotEmpty
    private String blindIndexKey;

}
