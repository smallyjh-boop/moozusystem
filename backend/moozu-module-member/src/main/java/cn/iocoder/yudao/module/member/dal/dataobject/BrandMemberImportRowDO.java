package cn.iocoder.yudao.module.member.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 会员导入行（品牌级）：手机号只存密文 + 盲索引 + 脱敏值 */
@TableName("moozu_member_import_row")
@Data
@EqualsAndHashCode(callSuper = true)
public class BrandMemberImportRowDO extends TenantBaseDO {

    public static final String ERROR = "ERROR";
    public static final String DUPLICATE = "DUPLICATE";
    public static final String EXISTING = "EXISTING";
    public static final String VALID = "VALID";
    public static final String IMPORTED = "IMPORTED";
    public static final String FAILED = "FAILED";
    /** 导入事务内的瞬时状态（认领），提交时已变为 IMPORTED */
    public static final String IMPORTING = "IMPORTING";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long batchId;
    private Integer rowNo;
    private String status;
    private String message;
    private String mobileCipher;
    private String mobileBlind;
    private String mobileMasked;
    private String countryCode;
    private String nickname;
    private String levelCode;
    private Long svPrincipal;
    private Long svBonus;
    private String cardTypeCode;
    private Integer cardTimes;
    private LocalDate cardExpireDate;
    private Long points;
    private Long memberId;
    private LocalDateTime importedAtUtc;
}
