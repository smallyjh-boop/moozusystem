package cn.iocoder.yudao.module.store.controller.admin.vo;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.Data;

import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 开店向导：门店基本信息 + 楼层 + 每层包房（自动生成房号）
 */
@Data
public class StoreSetupReqVO {

    @NotNull(message = "经营主体不能为空")
    private Long legalEntityId;
    @NotBlank(message = "门店编码不能为空")
    @Size(max = 32)
    private String code;
    @NotBlank(message = "门店名称不能为空")
    private String name;
    @Pattern(regexp = "^[A-Z]{2}$")
    private String countryCode = "CN";
    @NotBlank
    private String timezone = "Asia/Shanghai";
    @Pattern(regexp = "^[A-Z]{3}$")
    private String currency = "CNY";
    private String locale = "zh-CN";
    private LocalTime businessDayCutover = LocalTime.of(6, 0);
    /** 包房配额，null 不限 */
    @Min(1)
    private Integer roomQuota;
    private String address;
    private String contactPhone;

    /**
     * 房号规则：{floor} 楼层号，{seq} 层内序号（两位补零）。默认 V{floor}{seq}，如 V308
     */
    private String roomNoPattern = "V{floor}{seq}";

    @Valid
    private List<FloorSetup> floors = new ArrayList<>();

    @Data
    public static class FloorSetup {
        @NotNull(message = "楼层号不能为空")
        private Integer floorNo;
        private String name;
        @Valid
        private List<RoomGroup> roomGroups = new ArrayList<>();
    }

    /** 同一房型的一组包房 */
    @Data
    public static class RoomGroup {
        @NotBlank(message = "房型不能为空")
        private String roomType;
        @NotNull @Min(1) @Max(200)
        private Integer count;
        /** 每间客位数，空则用房型默认值 */
        @Min(0) @Max(20)
        private Integer seatCount;
    }

}
