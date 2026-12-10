package cn.iocoder.yudao.module.trade.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 账单明细：只追加；冲销写负数行 */
@TableName("moozu_bill_item")
@Data
@EqualsAndHashCode(callSuper = true)
public class BillItemDO extends StoreBaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long billId;
    private Integer seq;
    private String itemType;
    private String name;
    private Integer quantity;
    private Long unitPrice;
    private Long amount;
    private Long reversesItemId;
    private String refType;
    private Long refId;
    private LocalDate businessDate;
    private String idempotencyKey;
    private LocalDateTime createdAtUtc;
    /** 写入来源：CLOUD / GATEWAY / GATEWAY_OFFLINE，见 TradeOrigin */
    private String origin;
}
