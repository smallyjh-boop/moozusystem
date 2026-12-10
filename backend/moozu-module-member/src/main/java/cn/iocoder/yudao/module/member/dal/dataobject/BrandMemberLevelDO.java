package cn.iocoder.yudao.module.member.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 会员等级（品牌级） */
@TableName("moozu_member_level")
@Data
@EqualsAndHashCode(callSuper = true)
public class BrandMemberLevelDO extends TenantBaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String levelCode;
    private String name;
    private Integer levelRank;
    private Long thresholdSpend;
    private String currency;
    /** 实付万分比：10000 不打折 */
    private Integer discountBps;
    /** 0 启用 1 停用 */
    private Integer status;
}
