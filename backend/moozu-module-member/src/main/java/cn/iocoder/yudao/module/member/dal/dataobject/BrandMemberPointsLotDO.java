package cn.iocoder.yudao.module.member.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 积分批次（品牌级）：按到期日先后扣减 */
@TableName("moozu_member_points_lot")
@Data
@EqualsAndHashCode(callSuper = true)
public class BrandMemberPointsLotDO extends TenantBaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long memberId;
    private Long earnedPoints;
    private Long remaining;
    /** 到期日（该日起不可用）；空为永久 */
    private LocalDate expiresOn;
    private Long ledgerId;
}
