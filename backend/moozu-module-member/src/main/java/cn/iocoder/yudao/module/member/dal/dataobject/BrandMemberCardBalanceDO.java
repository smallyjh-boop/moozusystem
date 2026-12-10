package cn.iocoder.yudao.module.member.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 卡的次数池（品牌级）：剩余次数只经条件原子更新 */
@TableName("moozu_member_card_balance")
@Data
@EqualsAndHashCode(callSuper = true)
public class BrandMemberCardBalanceDO extends TenantBaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long cardId;
    private Long memberId;
    private Integer entryNo;
    /** 适用明细名称 JSON 数组 */
    private String items;
    /** 适用项编号 JSON 数组（"SVC_PRODUCT:商品编号" / "CLOCK_ITEM:服务项目编号"），购卡时按卡种快照；空 = 只按名称匹配 */
    private String itemRefs;
    private Integer totalTimes;
    private Integer remainingTimes;
}
