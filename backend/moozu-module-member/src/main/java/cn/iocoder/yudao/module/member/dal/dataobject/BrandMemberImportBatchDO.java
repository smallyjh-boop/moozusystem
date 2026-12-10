package cn.iocoder.yudao.module.member.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 会员导入批次（品牌级，审计凭证） */
@TableName("moozu_member_import_batch")
@Data
@EqualsAndHashCode(callSuper = true)
public class BrandMemberImportBatchDO extends TenantBaseDO {

    public static final String PRECHECKED = "PRECHECKED";
    public static final String IMPORTING = "IMPORTING";
    public static final String DONE = "DONE";
    public static final String CANCELLED = "CANCELLED";

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String fileName;
    private String fileSha256;
    private Long targetStoreId;
    private String currency;
    private String status;
    private Integer totalRows;
    private Integer validRows;
    private Integer errorRows;
    private Integer duplicateRows;
    private Integer existingRows;
    private Integer importedRows;
    private Integer failedRows;
    private Long totalPrincipal;
    private Long totalBonus;
    private Long operatorUserId;
    private Long confirmedBy;
    private LocalDateTime precheckedAtUtc;
    private LocalDateTime confirmedAtUtc;
    private LocalDateTime finishedAtUtc;
    private String lastError;
}
