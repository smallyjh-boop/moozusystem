package cn.iocoder.yudao.module.platform.controller.admin.vo;

import lombok.Data;

import java.time.LocalDateTime;
import java.util.Set;

/** 订阅详情（含实时状态、有效功能、当前用量） */
@Data
public class SubscriptionRespVO {
    private Long id;
    private Long brandTenantId;
    private String brandName;
    private Long planId;
    private String planCode;
    private String billingCycle;
    private String currency;
    /** 存储的状态（定时任务推进） */
    private String storedStatus;
    /** 实时状态（接口层判断用的同一套状态机） */
    private String status;
    private Boolean inTrial;
    private LocalDateTime periodStartUtc;
    private LocalDateTime paidUntilUtc;
    private LocalDateTime graceEndUtc;
    /** 品牌整体转只读的时刻（最后一家门店营业日结束） */
    private LocalDateTime readonlyEffectiveAtUtc;
    private Integer storeQuota;
    private Integer roomQuota;
    private Integer accountQuota;
    private Integer smsQuota;
    private Integer aiQuota;
    private Set<String> features;
    private Long storeCount;
    private Long roomCount;
}
