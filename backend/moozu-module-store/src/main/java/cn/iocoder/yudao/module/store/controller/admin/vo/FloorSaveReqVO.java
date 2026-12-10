package cn.iocoder.yudao.module.store.controller.admin.vo;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 楼层新增 / 修改（门店级） */
@Data
public class FloorSaveReqVO {
    /** 修改时必填 */
    private Long id;
    /** 楼层号，负数为地下层（-1 = B1） */
    @NotNull(message = "楼层号不能为空")
    @Min(value = -20, message = "楼层号不能小于 -20")
    @Max(value = 200, message = "楼层号不能大于 200")
    private Integer floorNo;
    /** 名称，空则按楼层号生成（2F / B1） */
    @Size(max = 32, message = "楼层名称最长 32 字")
    private String name;
    private Integer sort;
}
