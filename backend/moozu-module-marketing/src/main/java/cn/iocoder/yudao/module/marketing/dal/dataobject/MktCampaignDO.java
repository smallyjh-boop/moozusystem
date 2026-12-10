package cn.iocoder.yudao.module.marketing.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/** 营销活动（品牌级） */
@TableName("moozu_mkt_campaign")
@Data
@EqualsAndHashCode(callSuper = true)
public class MktCampaignDO extends TenantBaseDO {

    public static final String TYPE_COUPON_PUSH = "COUPON_PUSH";
    public static final String TYPE_BIRTHDAY = "BIRTHDAY";
    public static final String TYPE_DORMANT = "DORMANT";
    public static final String TYPE_RECHARGE_BONUS = "RECHARGE_BONUS";
    public static final String DRAFT = "DRAFT";
    public static final String ACTIVE = "ACTIVE";
    public static final String PAUSED = "PAUSED";
    public static final String ENDED = "ENDED";
    public static final String ONCE = "ONCE";
    public static final String DAILY = "DAILY";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String name;
    private String campaignType;
    private String status;
    private Long segmentId;
    private Long couponTemplateId;
    /** SMS / WECOM / MINI_APP，空为只发券 */
    private String channel;
    private String messageTemplate;
    /** 参数 JSON */
    private String params;
    /** ONCE / DAILY */
    private String schedule;
    private LocalDateTime startAtUtc;
    private LocalDateTime endAtUtc;
    private String lastRunKey;
}
