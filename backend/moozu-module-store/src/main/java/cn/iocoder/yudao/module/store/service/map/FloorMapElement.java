package cn.iocoder.yudao.module.store.service.map;

import lombok.Data;

import java.util.List;
import java.util.Set;

/**
 * 楼层地图元素（草稿里存的就是这个结构的数组，jsonb 列 moozu_floor_map.elements）。
 *
 * <pre>
 * {
 *   "id": "room-V301",          // 元素编号：同一张图内唯一，前端生成（≤64 字符）
 *   "type": "ROOM",             // ROOM / CORRIDOR / ELEVATOR / STAIRS / FRONT_DESK / BAR / RESTROOM / EXIT / LANDMARK
 *   "shape": "RECT",            // RECT（x,y,width,height,rotation）或 POLYGON（points 相对 x,y 的折线顶点 [x1,y1,x2,y2,...]）
 *   "x": 220, "y": 40,          // 画布坐标（像素，左上角为原点）
 *   "width": 140, "height": 90,
 *   "rotation": 0,              // 绕左上角顺时针角度
 *   "points": null,
 *   "label": "V301",            // 显示文字（地标名、包房号）
 *   "roomId": "1890...",        // 仅 ROOM：关联 moozu_room.id（发布时校验存在、属于本门店本楼层、不重复）
 *   "guide": "3F：出电梯沿走廊直走，左手边第 1 间（V301）",  // 仅 ROOM：到房文字指引（员工版、顾客版都有）
 *   "staffOnly": false,         // 仅员工可见（员工通道、库房等），顾客版去掉
 *   "staffNote": null           // 员工备注，顾客版去掉
 * }
 * </pre>
 */
@Data
public class FloorMapElement {

    public static final String TYPE_ROOM = "ROOM";
    public static final Set<String> TYPES = Set.of("ROOM", "CORRIDOR", "ELEVATOR", "STAIRS", "FRONT_DESK", "BAR",
            "RESTROOM", "EXIT", "LANDMARK");
    public static final String SHAPE_RECT = "RECT";
    public static final String SHAPE_POLYGON = "POLYGON";

    private String id;
    private String type;
    private String shape = SHAPE_RECT;
    private Integer x;
    private Integer y;
    private Integer width;
    private Integer height;
    private Integer rotation;
    private List<Integer> points;
    private String label;
    private Long roomId;
    private String guide;
    private Boolean staffOnly;
    private String staffNote;

    public boolean isRoom() {
        return TYPE_ROOM.equals(type);
    }

    public boolean staffOnly() {
        return Boolean.TRUE.equals(staffOnly);
    }

}
