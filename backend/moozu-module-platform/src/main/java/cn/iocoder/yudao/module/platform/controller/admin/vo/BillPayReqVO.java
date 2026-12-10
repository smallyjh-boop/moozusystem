package cn.iocoder.yudao.module.platform.controller.admin.vo;

import jakarta.validation.constraints.*;
import lombok.Data;

/** 登记账单付款（续费） */
@Data
public class BillPayReqVO {

    @NotNull
    private Long billId;
    /** 付款凭证号（模拟支付 / 线下转账） */
    private String payRef;

}
