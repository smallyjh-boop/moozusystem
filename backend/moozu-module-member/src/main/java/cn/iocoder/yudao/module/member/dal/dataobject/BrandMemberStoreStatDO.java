package cn.iocoder.yudao.module.member.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;

/** 会员分店到店统计（品牌级） */
@TableName("moozu_member_store_stat")
@Data
@EqualsAndHashCode(callSuper = true)
public class BrandMemberStoreStatDO extends TenantBaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long memberId;
    private Long visitStoreId;
    private Integer visitCount;
    private Long totalSpend;
    private String currency;
    private LocalDate lastVisitDate;
}
