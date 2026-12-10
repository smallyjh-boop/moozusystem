package cn.iocoder.yudao.module.clock.controller.admin.vo;

import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** 钟单分页项：钟单主要字段 + 技师工号 / 姓名、房号（时间均为 UTC） */
@Data
public class ClockOrderPageItemVO {
    private Long id;
    private Long storeId;
    private Long sessionId;
    private Long roomId;
    private String roomNo;
    private Long seatId;
    private Long technicianId;
    private String techNo;
    private String technicianName;
    private Long itemId;
    private String itemName;
    private Long itemPrice;
    private String currency;
    private Integer durationMinutes;
    private String dispatchType;
    private String status;
    private Integer extensionUnits;
    private LocalDate businessDate;
    private LocalDateTime dispatchedAtUtc;
    private LocalDateTime startedAtUtc;
    private LocalDateTime plannedEndAtUtc;
    private LocalDateTime finishedAtUtc;
    private LocalDateTime cancelledAtUtc;
    private Integer actualMinutes;
    private Integer billedUnits;
    private Long billAmount;
    private String cancelReason;
}
