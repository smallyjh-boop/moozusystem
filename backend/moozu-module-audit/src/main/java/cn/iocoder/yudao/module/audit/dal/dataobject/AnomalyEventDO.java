package cn.iocoder.yudao.module.audit.dal.dataobject;

import cn.iocoder.yudao.framework.store.core.db.StoreBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Set;

/** 账实核对异常事件（门店级） */
@TableName("moozu_audit_anomaly")
@Data
@EqualsAndHashCode(callSuper = true)
public class AnomalyEventDO extends StoreBaseDO {

    public static final String SESSION_POWER_MISMATCH = "SESSION_POWER_MISMATCH";
    public static final String POWER_NO_SESSION = "POWER_NO_SESSION";
    public static final String CLOCK_NOT_BILLED = "CLOCK_NOT_BILLED";
    public static final String SONG_NO_SESSION = "SONG_NO_SESSION";
    /** 断网收银重放：店内金额与云端不一致（已按店内实收入账） */
    public static final String OFFLINE_MISMATCH = "OFFLINE_MISMATCH";
    /** 断网期间的操作恢复后被云端拒绝（没有入账，需人工处理） */
    public static final String OFFLINE_REJECTED = "OFFLINE_REJECTED";

    public static final String LOW = "LOW";
    public static final String MEDIUM = "MEDIUM";
    public static final String HIGH = "HIGH";

    public static final String OPEN = "OPEN";
    public static final String CONFIRMED = "CONFIRMED";
    public static final String DISMISSED = "DISMISSED";
    public static final String RESOLVED = "RESOLVED";
    public static final Set<String> HANDLED_STATUSES = Set.of(CONFIRMED, DISMISSED, RESOLVED);

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private LocalDate businessDate;
    private String anomalyType;
    private String level;
    private Long roomId;
    private Long sessionId;
    private String refType;
    private Long refId;
    private String dedupKey;
    private String title;
    /** JSON */
    private String evidence;
    private Long amount;
    private Long minutes;
    private String status;
    private LocalDateTime detectedAtUtc;
    private LocalDateTime lastDetectedAtUtc;
    private Long handlerUserId;
    private LocalDateTime handledAtUtc;
    private String handleNote;

}
