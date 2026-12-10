package cn.iocoder.yudao.module.pay.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/** 支付回调日志（门店级，只追加） */
@TableName("moozu_pay_notify_log")
@Data
@EqualsAndHashCode(callSuper = true)
public class MoozuPayNotifyLogDO extends StoreBaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String channel;
    private String orderNo;
    private String bodySha256;
    private Boolean verified;
    private String result;
    private LocalDateTime receivedAtUtc;
}
