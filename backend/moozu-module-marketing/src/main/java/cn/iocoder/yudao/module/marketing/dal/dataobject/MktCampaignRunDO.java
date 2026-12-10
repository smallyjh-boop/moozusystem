package cn.iocoder.yudao.module.marketing.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/** 活动执行批次（品牌级） */
@TableName("moozu_mkt_campaign_run")
@Data
@EqualsAndHashCode(callSuper = true)
public class MktCampaignRunDO extends TenantBaseDO {

    public static final String RUNNING = "RUNNING";
    public static final String DONE = "DONE";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long campaignId;
    private String runKey;
    private String status;
    private Integer targeted;
    private Integer sent;
    private Integer skipped;
    private Integer failed;
    private Integer couponsIssued;
    private LocalDateTime startedAtUtc;
    private LocalDateTime finishedAtUtc;
}
