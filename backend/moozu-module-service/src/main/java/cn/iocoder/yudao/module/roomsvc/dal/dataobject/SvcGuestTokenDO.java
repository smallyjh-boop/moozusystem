package cn.iocoder.yudao.module.roomsvc.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/** 顾客会话令牌（门店级），只存摘要 */
@TableName("moozu_svc_guest_token")
@Data
@EqualsAndHashCode(callSuper = true)
public class SvcGuestTokenDO extends StoreBaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String tokenHash;
    private Long sessionId;
    private Long roomId;
    private LocalDateTime issuedAtUtc;
    private LocalDateTime expiresAtUtc;
}
