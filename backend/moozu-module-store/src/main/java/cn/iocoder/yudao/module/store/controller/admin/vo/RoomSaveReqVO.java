package cn.iocoder.yudao.module.store.controller.admin.vo;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
public class RoomSaveReqVO {
    private Long id;
    @NotNull(message = "楼层不能为空")
    private Long floorId;
    private Long areaId;
    @NotBlank(message = "房号不能为空")
    private String roomNo;
    private String name;
    @NotBlank(message = "房型不能为空")
    private String roomType;
    @Min(0) @Max(20)
    private Integer seatCount;
    private Integer status = 0;
    private Integer sort = 0;
}
