package cn.iocoder.yudao.module.pay.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;


/** 收款可退余额（门店级） */
@TableName("moozu_pay_refundable")
@Data
@EqualsAndHashCode(callSuper = true)
public class MoozuPayRefundableDO extends StoreBaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long paymentId;
    private Long billId;
    private String method;
    private Long paidAmount;
    private Long refundedAmount;
}
