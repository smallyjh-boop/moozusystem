package cn.iocoder.yudao.module.trade.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 储值账户（品牌级）：本金与赠送金分开 */
@TableName("moozu_sv_account")
@Data
@EqualsAndHashCode(callSuper = true)
public class SvAccountDO extends TenantBaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long memberId;
    private Long issuerEntityId;
    private String currency;
    private Long principalBalance;
    private Long bonusBalance;
    private Integer status;
}
