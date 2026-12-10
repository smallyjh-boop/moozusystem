package cn.iocoder.yudao.module.roomsvc.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/** 出品单（门店级） */
@TableName("moozu_svc_ticket")
@Data
@EqualsAndHashCode(callSuper = true)
public class SvcTicketDO extends StoreBaseDO {

    public static final String PENDING = "PENDING";
    public static final String PRINTED = "PRINTED";
    public static final String DONE = "DONE";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long orderId;
    private Long roomId;
    private String station;
    private String content;
    /** PENDING / PRINTED / DONE */
    private String status;
    private String printerRef;
    private LocalDateTime createdAtUtc;
    private LocalDateTime printedAtUtc;
    private LocalDateTime doneAtUtc;
}
