package cn.iocoder.yudao.module.member.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;

/** 品牌会员档案（品牌级）。手机号不在这里：经 accountId 关联平台全局账号（密文 + 盲索引） */
@TableName("moozu_member")
@Data
@EqualsAndHashCode(callSuper = true)
public class BrandMemberDO extends TenantBaseDO {

    public static final int STATUS_NORMAL = 0;
    public static final int STATUS_DISABLED = 1;

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    /** 平台全局账号（不对外返回，避免跨品牌关联同一个人） */
    private Long accountId;
    private String nickname;
    /** 0 未知 1 男 2 女 */
    private Integer gender;
    private Integer birthdayMonth;
    private Integer birthdayDay;
    private String levelCode;
    /** 见 MemberSource */
    private String source;
    /** 开卡门店 */
    private Long homeStoreId;
    private Integer status;
    private Integer visitCount;
    private Long totalSpend;
    private String spendCurrency;
    private LocalDate lastVisitDate;
    private Long favoriteStoreId;
}
