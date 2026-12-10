package cn.iocoder.yudao.module.roomsvc.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 点单明细（门店级） */
@TableName("moozu_svc_order_line")
@Data
@EqualsAndHashCode(callSuper = true)
public class SvcOrderLineDO extends StoreBaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long orderId;
    private Integer lineNo;
    private Long skuId;
    private String productName;
    private String specName;
    private Integer quantity;
    private Long unitPrice;
    private Long amount;
    private String station;
    private Long billItemId;
}
