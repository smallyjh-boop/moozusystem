package cn.iocoder.yudao.module.member.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 次卡 / 套餐卡卡种（品牌级） */
@TableName("moozu_member_card_type")
@Data
@EqualsAndHashCode(callSuper = true)
public class BrandMemberCardTypeDO extends TenantBaseDO {

    public static final String KIND_COUNT = "COUNT";
    public static final String KIND_PACKAGE = "PACKAGE";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String code;
    private String name;
    /** COUNT / PACKAGE */
    private String cardKind;
    /** 次数池 JSON：[{"items":["足疗60分钟"],"times":10}] */
    private String entries;
    private Integer validDays;
    private Long price;
    private String currency;
    /** 适用门店 JSON 数组，空为全品牌 */
    private String storeIds;
    /** 0 在售 1 停售 */
    private Integer status;
}
