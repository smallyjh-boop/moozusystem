package cn.iocoder.yudao.module.member.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 会员到店记录（品牌级，只追加）：(tenant_id, bill_id) 唯一，是到店统计的幂等凭证 */
@TableName("moozu_member_visit")
@Data
@EqualsAndHashCode(callSuper = true)
public class BrandMemberVisitDO extends TenantBaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long memberId;
    private Long billId;
    private Long visitStoreId;
    private LocalDate businessDate;
    private Long amount;
    private String currency;
    private LocalDateTime createdAtUtc;
}
