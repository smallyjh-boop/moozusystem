package cn.iocoder.yudao.module.app.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/** 小程序码短码（门店级）：包房码、加钟确认码 */
@TableName("moozu_app_scene")
@Data
@EqualsAndHashCode(callSuper = true)
public class MiniSceneDO extends StoreBaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    public static final String TYPE_ROOM = "ROOM";
    public static final String TYPE_CLOCK_EXT = "CLOCK_EXT";

    /** scene 明文 SHA-256（十六进制） */
    private String codeHash;
    private String sceneType;
    private Long roomId;
    private Long refId;
    /** 随码秘密的 AES-GCM 密文（密钥由 scene 明文派生） */
    private String secretCipher;
    /** 包房码 scene 明文的密文（AES-GCM，密钥只在配置里，附加数据 = 租户|门店|包房）：重新打印贴纸时能印出同一个码；加钟确认码为空 */
    private String codeCipher;
    private LocalDateTime expiresAtUtc;
    private Integer revoked;
    private LocalDateTime revokedAtUtc;
    private Integer useCount;
    private LocalDateTime lastUsedAtUtc;
    private String remark;

}
