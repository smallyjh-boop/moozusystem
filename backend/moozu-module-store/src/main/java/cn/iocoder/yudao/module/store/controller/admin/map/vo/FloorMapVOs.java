package cn.iocoder.yudao.module.store.controller.admin.map.vo;

import cn.iocoder.yudao.module.store.service.map.FloorMapElement;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/** 楼层地图接口的请求 / 响应对象 */
public final class FloorMapVOs {

    private FloorMapVOs() {
    }

    @Schema(description = "保存草稿")
    @Data
    public static class SaveDraftReq {
        @NotNull(message = "楼层不能为空")
        private Long floorId;
        @Schema(description = "草稿修订号（乐观锁）：传了且与库里不同则拒绝；首次保存或不关心并发时可不传")
        private Integer revision;
        @NotNull @Min(100) @Max(10000)
        private Integer canvasWidth;
        @NotNull @Min(100) @Max(10000)
        private Integer canvasHeight;
        @Size(max = 512)
        private String backgroundUrl;
        @NotNull @Size(max = 2000, message = "单张地图最多 2000 个元素")
        private List<FloorMapElement> elements = new ArrayList<>();
    }

    @Schema(description = "按开店向导生成方格草稿")
    @Data
    public static class GenerateReq {
        @Schema(description = "楼层；空则为所有楼层生成")
        private Long floorId;
        @Schema(description = "已有草稿时是否覆盖")
        private boolean overwrite;
    }

    @Data
    public static class DraftResp {
        private Long id;
        private Long floorId;
        /** 草稿基于的已发布版本号（0 = 从未发布） */
        private Integer version;
        private Integer revision;
        private Integer canvasWidth;
        private Integer canvasHeight;
        private String backgroundUrl;
        private List<FloorMapElement> elements;
        private LocalDateTime updateTime;
    }

    @Data
    public static class FloorSummary {
        private Long floorId;
        private Integer floorNo;
        private String floorName;
        private int roomCount;
        private boolean hasDraft;
        private Integer draftRevision;
        private Integer draftBaseVersion;
        private Integer publishedVersion;
        private LocalDateTime publishedAtUtc;
    }

    @Data
    public static class PublishResp {
        private Long floorId;
        private Integer version;
        /** 不阻断发布的提示（如本楼层有包房没放到地图上） */
        private List<String> warnings = new ArrayList<>();
    }

    @Schema(description = "新增 / 修改定位码")
    @Data
    public static class LocatorSaveReq {
        private Long id;
        @NotBlank @Size(max = 32) @Pattern(regexp = "^[A-Za-z0-9_-]+$", message = "编码只能是字母、数字、下划线、横线")
        private String code;
        @NotBlank @Size(max = 64)
        private String name;
        @NotNull
        private Long floorId;
        @NotNull @Min(0) @Max(10000)
        private Integer x;
        @NotNull @Min(0) @Max(10000)
        private Integer y;
        @NotNull @Min(0) @Max(359)
        private Integer headingDeg;
        @Min(0) @Max(1)
        private Integer status = 0;
    }

}
