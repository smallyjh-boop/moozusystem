package cn.iocoder.yudao.module.roomsvc.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 还款核销明细（品牌级） */
@TableName("moozu_svc_corp_repayment_alloc")
@Data
@EqualsAndHashCode(callSuper = true)
public class CorpRepaymentAllocDO extends TenantBaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long repaymentId;
    private Long chargeId;
    private Long amount;
}
