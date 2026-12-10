package cn.iocoder.yudao.module.store.service.map;

import cn.iocoder.yudao.module.store.dal.dataobject.RoomDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreFloorDO;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 开店向导：按楼层与包房自动排布方格地图草稿（架构方案 10.1）。
 *
 * 排布：每条"走廊带"上下各一排包房，走廊在中间；左侧一列放电梯、楼梯和连通各走廊带的竖向通道，右侧一列放洗手间、出口、
 * （首层）前台。包房按 sort 顺序先排上排再排下排。每间包房按位置生成一段文字指引草稿（面朝走廊深处行走时，上排在左手边）。
 * 纯函数，无数据库访问。
 */
public final class FloorMapGridGenerator {

    static final int MARGIN = 40;
    static final int SIDE = 180;
    static final int ROOM_W = 140;
    static final int ROOM_H = 90;
    static final int GAP = 16;
    static final int CORRIDOR_H = 60;
    static final int ROW_GAP = 10;
    static final int BAND_GAP = 40;
    static final int RIGHT_COL = 130;
    static final int MAX_PER_ROW = 8;

    private FloorMapGridGenerator() {
    }

    public record Result(int canvasWidth, int canvasHeight, List<FloorMapElement> elements) {
    }

    /**
     * @param groundFloor 是否首层（放前台）
     */
    public static Result generate(StoreFloorDO floor, List<RoomDO> rooms, boolean groundFloor) {
        List<RoomDO> sorted = new ArrayList<>(rooms);
        sorted.sort(Comparator.comparing((RoomDO r) -> r.getSort() == null ? 0 : r.getSort())
                .thenComparing(RoomDO::getRoomNo));
        int n = sorted.size();
        int perRow = Math.max(1, Math.min(MAX_PER_ROW, (n + 1) / 2));
        int bands = Math.max(1, (n + 2 * perRow - 1) / (2 * perRow));
        int bandH = 2 * ROOM_H + CORRIDOR_H + 2 * ROW_GAP;
        int roomsX = MARGIN + SIDE;
        int roomsEndX = roomsX + perRow * (ROOM_W + GAP) - GAP;
        int width = roomsEndX + GAP + RIGHT_COL + MARGIN;
        int height = Math.max(MARGIN * 2 + bands * bandH + (bands - 1) * BAND_GAP, MARGIN * 2 + 3 * 80);
        String floorName = floor.getName() != null ? floor.getName() : floor.getFloorNo() + "F";

        List<FloorMapElement> elements = new ArrayList<>();
        int idx = 0;
        for (int b = 0; b < bands; b++) {
            int topY = MARGIN + b * (bandH + BAND_GAP);
            int corridorY = topY + ROOM_H + ROW_GAP;
            int rowBY = corridorY + CORRIDOR_H + ROW_GAP;
            elements.add(rect("corridor-" + (b + 1), "CORRIDOR", MARGIN + 110, corridorY,
                    roomsEndX - (MARGIN + 110), CORRIDOR_H, "走廊" + (bands > 1 ? (b + 1) : "")));
            for (int row = 0; row < 2; row++) {
                for (int i = 0; i < perRow && idx < n; i++, idx++) {
                    RoomDO room = sorted.get(idx);
                    FloorMapElement e = rect("room-" + room.getId(), FloorMapElement.TYPE_ROOM,
                            roomsX + i * (ROOM_W + GAP), row == 0 ? topY : rowBY, ROOM_W, ROOM_H, room.getRoomNo());
                    e.setRoomId(room.getId());
                    e.setGuide(guide(floorName, b, row == 0, i + 1, room.getRoomNo()));
                    elements.add(e);
                }
            }
        }
        // 左列：电梯、楼梯；多条走廊带时加竖向通道
        elements.add(rect("elevator", "ELEVATOR", MARGIN, MARGIN, 100, ROOM_H, "电梯"));
        elements.add(rect("stairs", "STAIRS", MARGIN, MARGIN + ROOM_H + ROW_GAP + CORRIDOR_H + ROW_GAP, 100, ROOM_H, "楼梯"));
        if (bands > 1) {
            int spineTop = MARGIN + ROOM_H + ROW_GAP;
            int spineBottom = MARGIN + (bands - 1) * (bandH + BAND_GAP) + ROOM_H + ROW_GAP + CORRIDOR_H;
            elements.add(rect("corridor-spine", "CORRIDOR", MARGIN + 110, spineTop, 60, spineBottom - spineTop, "通道"));
        }
        // 右列：洗手间、出口、（首层）前台
        int rightX = roomsEndX + GAP;
        elements.add(rect("restroom", "RESTROOM", rightX, MARGIN, 100, 70, "洗手间"));
        elements.add(rect("exit", "EXIT", rightX, MARGIN + 80, 100, 70, "安全出口"));
        if (groundFloor) {
            elements.add(rect("front-desk", "FRONT_DESK", rightX, MARGIN + 160, 100, 70, "前台"));
        }
        return new Result(width, height, elements);
    }

    static String guide(String floorName, int band, boolean upperRow, int nth, String roomNo) {
        String side = upperRow ? "左" : "右";
        if (band == 0) {
            return String.format("%s：出电梯沿走廊直走，%s手边第 %d 间（%s）", floorName, side, nth, roomNo);
        }
        return String.format("%s：出电梯沿左侧通道走到第 %d 条走廊转入，%s手边第 %d 间（%s）",
                floorName, band + 1, side, nth, roomNo);
    }

    private static FloorMapElement rect(String id, String type, int x, int y, int w, int h, String label) {
        FloorMapElement e = new FloorMapElement();
        e.setId(id);
        e.setType(type);
        e.setShape(FloorMapElement.SHAPE_RECT);
        e.setX(x);
        e.setY(y);
        e.setWidth(w);
        e.setHeight(h);
        e.setRotation(0);
        e.setLabel(label);
        e.setStaffOnly(false);
        return e;
    }

}
