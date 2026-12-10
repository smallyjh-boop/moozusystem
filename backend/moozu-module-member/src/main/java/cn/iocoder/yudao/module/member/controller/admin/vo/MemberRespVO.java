package cn.iocoder.yudao.module.member.controller.admin.vo;

import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 会员详情 / 列表项（脱敏）：手机号只给脱敏值；不返回全局账号编号（避免跨品牌关联同一个人）。
 */
@Data
public class MemberRespVO {
    private Long id;
    /** 脱敏手机号，如 138****0000 */
    private String mobileMasked;
    private String countryCallingCode;
    private String nickname;
    private Integer gender;
    /** 生日 MM-DD */
    private String birthday;
    private String levelCode;
    private String levelName;
    private List<String> tags;
    private String source;
    private Long homeStoreId;
    private Integer status;
    private Integer visitCount;
    private Long totalSpend;
    private String spendCurrency;
    private LocalDate lastVisitDate;
    private Long favoriteStoreId;
    private LocalDateTime createTime;
    /** 分店统计（仅详情返回） */
    private List<StoreStat> storeStats;

    @Data
    public static class StoreStat {
        private Long storeId;
        private Integer visitCount;
        private Long totalSpend;
        private String currency;
        private LocalDate lastVisitDate;
    }
}
