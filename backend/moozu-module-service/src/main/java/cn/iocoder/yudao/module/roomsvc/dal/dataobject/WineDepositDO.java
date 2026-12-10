package cn.iocoder.yudao.module.roomsvc.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 存酒（门店级） */
@TableName("moozu_svc_wine")
@Data
@EqualsAndHashCode(callSuper = true)
public class WineDepositDO extends StoreBaseDO {

    public static final String STORED = "STORED";
    public static final String TAKEN = "TAKEN";
    public static final String EXPIRED = "EXPIRED";
    public static final String DISPOSED = "DISPOSED";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String depositNo;
    /** 寄存人全局账号 */
    private Long accountId;
    private Long memberId;
    private String productName;
    private String unit;
    private Integer quantity;
    private Integer remaining;
    private LocalDate expireDate;
    private String photoUrl;
    private String status;
    private LocalDate businessDate;
    private LocalDateTime depositedAtUtc;
    private Long operatorUserId;
    private String remark;
    private String idempotencyKey;
}
