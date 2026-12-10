package cn.iocoder.yudao.module.member.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 会员积分账户（品牌级） */
@TableName("moozu_member_points_account")
@Data
@EqualsAndHashCode(callSuper = true)
public class BrandMemberPointsAccountDO extends TenantBaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long memberId;
    private Long balance;
    private Long totalEarned;
    private Long totalUsed;
    private Long totalExpired;
}
