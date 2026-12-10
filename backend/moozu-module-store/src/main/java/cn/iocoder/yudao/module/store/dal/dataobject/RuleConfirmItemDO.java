package cn.iocoder.yudao.module.store.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 规则确认单的快照明细（租户级，只追加）：确认时每条规则的默认值、品牌值、门店值、生效值及来源 */
@TableName("moozu_rule_confirm_item")
@Data
@EqualsAndHashCode(callSuper = true)
public class RuleConfirmItemDO extends TenantBaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long confirmId;
    private Integer sort;
    private String category;
    private String configKey;
    private String ruleName;
    private String decisionRef;
    private String valueType;
    private String description;
    private String defaultValue;
    private String brandValue;
    private String storeValue;
    private String effectiveValue;
    /** 生效值的展示文字（含中文含义） */
    private String effectiveDisplay;
    /** PLATFORM / BRAND / STORE */
    private String source;

}
