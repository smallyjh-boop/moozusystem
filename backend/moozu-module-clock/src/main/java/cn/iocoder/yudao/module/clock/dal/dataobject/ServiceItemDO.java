package cn.iocoder.yudao.module.clock.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 服务项目（品牌级）：一个钟的时长与价格 */
@TableName("moozu_clock_service_item")
@Data
@EqualsAndHashCode(callSuper = true)
public class ServiceItemDO extends TenantBaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String code;
    private String name;
    /** FOOT / MASSAGE / EAR / SPA / OTHER */
    private String category;
    private Integer durationMinutes;
    /** 一个钟的价格（最小货币单位） */
    private Long price;
    private String currency;
    /** 提成规则编号（kind=COMMISSION）；为空不计提成 */
    private String commissionRuleId;
    /** 0 启用 1 停用 */
    private Integer status;
    private Integer sort;
}
