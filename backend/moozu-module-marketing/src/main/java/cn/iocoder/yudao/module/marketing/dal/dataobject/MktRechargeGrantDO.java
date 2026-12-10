package cn.iocoder.yudao.module.marketing.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/** 充值送记录（品牌级） */
@TableName("moozu_mkt_recharge_grant")
@Data
@EqualsAndHashCode(callSuper = true)
public class MktRechargeGrantDO extends TenantBaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long campaignId;
    private Long memberId;
    private Long occurredStoreId;
    private Long principal;
    private Long bonus;
    private Long couponId;
    private Long svLedgerId;
    private String idempotencyKey;
    private LocalDateTime createdAtUtc;
}
