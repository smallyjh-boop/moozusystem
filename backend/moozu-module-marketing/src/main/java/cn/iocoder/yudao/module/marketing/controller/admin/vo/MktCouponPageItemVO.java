package cn.iocoder.yudao.module.marketing.controller.admin.vo;

import lombok.Data;

import java.time.LocalDateTime;

/** 券记录分页项：券 + 模板名称 + 会员昵称（不含手机号）；effectiveStatus 把到期未处理的 UNUSED 显示为 EXPIRED */
@Data
public class MktCouponPageItemVO {
    private Long id;
    private Long templateId;
    private String templateName;
    private Long memberId;
    private String memberNickname;
    private String couponNo;
    private String status;
    private String effectiveStatus;
    private String source;
    private Long campaignId;
    private LocalDateTime issuedAtUtc;
    private LocalDateTime expiresAtUtc;
    private Long usedBillId;
    private Long usedStoreId;
    private LocalDateTime usedAtUtc;
    private Long discountAmount;
}
