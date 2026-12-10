package cn.iocoder.yudao.module.trade.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 开台会话 */
@TableName("moozu_room_session")
@Data
@EqualsAndHashCode(callSuper = true)
public class RoomSessionDO extends StoreBaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private LocalDate businessDate;
    private String status;
    private Integer guestCount;
    private Long mergedIntoSessionId;
    private LocalDateTime openedAtUtc;
    private LocalDateTime closedAtUtc;
    private String idempotencyKey;
    /** 写入来源：CLOUD / GATEWAY / GATEWAY_OFFLINE，见 TradeOrigin */
    private String origin;
    /** 绑定的品牌会员（空为散客），结账计价按会员等级 */
    private Long memberId;
}
