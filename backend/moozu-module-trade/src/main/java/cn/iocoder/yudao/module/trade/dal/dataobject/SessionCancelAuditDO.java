package cn.iocoder.yudao.module.trade.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 开台取消审计（防飞单）：每次误开台取消一行，只追加 */
@TableName("moozu_session_cancel_audit")
@Data
@EqualsAndHashCode(callSuper = true)
public class SessionCancelAuditDO extends StoreBaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long sessionId;
    private Long billId;
    /** 取消时占用的包房（最后一段） */
    private Long roomId;
    /** 会话的营业日（开台时算好） */
    private LocalDate businessDate;
    private LocalDateTime openedAtUtc;
    private LocalDateTime cancelledAtUtc;
    /** 开台时长（秒） */
    private Long openSeconds;
    /** 当时生效的宽限分钟数（配置 trade.session.cancelGraceMinutes） */
    private Integer graceMinutes;
    /** 取消时账单是否有未冲销的明细 */
    private Boolean hadItems;
    /** 是否越权取消（超过宽限或已有明细，经店长授权） */
    private Boolean overridden;
    private Long operatorUserId;
    /** 授权人（越权取消时为持有 trade:session:cancel-override 的用户） */
    private Long authorizerUserId;
    private String reason;
    private String idempotencyKey;
    /** 写入来源：CLOUD / GATEWAY / GATEWAY_OFFLINE */
    private String origin;
}
