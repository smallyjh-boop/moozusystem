package cn.iocoder.yudao.module.store.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * 规则确认单的确认记录（租户级，只追加）：品牌或门店负责人对"当前整张单"签字确认。
 * 门店确认记在 scope_store_id（不用 store_id 列：品牌确认没有门店，查询时按当前门店上下文自行过滤）。
 */
@TableName("moozu_rule_confirm")
@Data
@EqualsAndHashCode(callSuper = true)
public class RuleConfirmDO extends TenantBaseDO {

    public static final String LEVEL_BRAND = "BRAND";
    public static final String LEVEL_STORE = "STORE";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    /** BRAND 品牌确认 / STORE 门店确认 */
    private String confirmLevel;
    /** 门店确认的门店编号（品牌确认为空） */
    private Long scopeStoreId;
    /** 门店名称快照 */
    private String scopeStoreName;
    private Long confirmerUserId;
    private String confirmerName;
    private LocalDateTime confirmedAtUtc;
    /** 规则条数 */
    private Integer ruleCount;
    /** 与平台默认值不同的条数 */
    private Integer customizedCount;
    /** 快照摘要（SHA-256，键 + 生效值 + 来源），确认时与页面看到的一致才允许确认 */
    private String sheetDigest;
    private String remark;

}
