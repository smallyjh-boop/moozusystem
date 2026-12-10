package cn.iocoder.yudao.module.app.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/** 顾客会话令牌（门店级）：扫包房码签发，只能操作签发时的开台会话 */
@TableName("moozu_app_room_token")
@Data
@EqualsAndHashCode(callSuper = true)
public class MiniRoomTokenDO extends StoreBaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    /** 令牌 SHA-256（十六进制） */
    private String tokenHash;
    private Long roomId;
    private Long sessionId;
    private Long sceneId;
    private Long memberTokenId;
    private Long memberId;
    private String openId;
    private LocalDateTime expiresAtUtc;
    private Integer revoked;
    private LocalDateTime lastSeenAtUtc;

}
