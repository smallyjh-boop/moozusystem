package cn.iocoder.yudao.module.marketing.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/** 营销退订（品牌级） */
@TableName("moozu_mkt_unsubscribe")
@Data
@EqualsAndHashCode(callSuper = true)
public class MktUnsubscribeDO extends TenantBaseDO {

    public static final String ALL = "ALL";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long memberId;
    /** SMS / WECOM / MINI_APP / ALL */
    private String channel;
    private String reason;
    private LocalDateTime createdAtUtc;
}
