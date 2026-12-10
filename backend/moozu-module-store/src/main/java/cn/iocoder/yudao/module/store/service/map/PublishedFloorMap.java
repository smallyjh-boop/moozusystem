package cn.iocoder.yudao.module.store.service.map;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 已发布地图 JSON（员工版 / 顾客版各一份，发布时生成，存 moozu_floor_map.staff_json / customer_json）。
 * 编号一律用字符串（雪花 ID 超出 JS 安全整数）。实时房态不在这里，由房态聚合接口单独提供。
 *
 * 顾客版与员工版的差异：
 * <ul>
 *     <li>去掉 staffOnly 元素（员工通道、库房等）</li>
 *     <li>去掉员工备注 staffNote、房型 roomType、客位数 seatCount、区域 areaId</li>
 *     <li>两版都不含任何包房状态（顾客看不到其他包房是否有人）</li>
 * </ul>
 * TODO 对象存储 + 签名地址、门店网关缓存（架构方案 10.2）；当前直接存库、走接口取。
 */
@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
public class PublishedFloorMap {

    public static final String AUDIENCE_STAFF = "STAFF";
    public static final String AUDIENCE_CUSTOMER = "CUSTOMER";

    private int schemaVersion = 1;
    private String audience;
    private String storeId;
    private String floorId;
    private Integer floorNo;
    private String floorName;
    private Integer version;
    /** 发布时间（UTC 毫秒） */
    private Long publishedAt;
    private Canvas canvas;
    private List<Element> elements = new ArrayList<>();
    private List<Locator> locators = new ArrayList<>();

    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class Canvas {
        private Integer width;
        private Integer height;
        private String backgroundUrl;
    }

    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class Element {
        private String id;
        private String type;
        private String shape;
        private Integer x;
        private Integer y;
        private Integer width;
        private Integer height;
        private Integer rotation;
        private List<Integer> points;
        private String label;
        private String roomId;
        private String roomNo;
        private String roomName;
        private String guide;
        // ---- 以下仅员工版 ----
        private String roomType;
        private Integer seatCount;
        private String areaId;
        private Boolean staffOnly;
        private String staffNote;
    }

    @Data
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class Locator {
        private String code;
        private String name;
        private Integer x;
        private Integer y;
        private Integer headingDeg;
    }

}
