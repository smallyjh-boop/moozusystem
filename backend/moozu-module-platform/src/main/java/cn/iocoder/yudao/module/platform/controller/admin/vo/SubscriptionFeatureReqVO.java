package cn.iocoder.yudao.module.platform.controller.admin.vo;

import jakarta.validation.constraints.*;
import java.util.ArrayList;
import java.util.List;
import lombok.Data;

/** 订阅单独开通 / 关闭功能（按租户灰度） */
@Data
public class SubscriptionFeatureReqVO {

    @NotNull
    private Long subscriptionId;
    private List<String> extraFeatures = new ArrayList<>();
    private List<String> disabledFeatures = new ArrayList<>();

}
