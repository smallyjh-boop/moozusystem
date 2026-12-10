package cn.iocoder.yudao.module.store.controller.admin.vo;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.time.LocalDateTime;

@Data
public class StoreStaffSaveReqVO {
    @NotNull(message = "门店不能为空")
    private Long storeId;
    @NotNull(message = "员工不能为空")
    private Long userId;
    @NotBlank(message = "岗位不能为空")
    private String staffRole;
    private LocalDateTime validFrom;
    private LocalDateTime validTo;
}
