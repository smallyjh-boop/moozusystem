package cn.iocoder.yudao.module.pay.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/** 分账记录（门店级） */
@TableName("moozu_pay_profit_share")
@Data
@EqualsAndHashCode(callSuper = true)
public class MoozuPayProfitShareDO extends StoreBaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long payOrderId;
    private String shareNo;
    private String receiver;
    private Long amount;
    private String status;
    private String description;
    private LocalDateTime returnedAtUtc;
    private LocalDateTime createdAtUtc;
}
