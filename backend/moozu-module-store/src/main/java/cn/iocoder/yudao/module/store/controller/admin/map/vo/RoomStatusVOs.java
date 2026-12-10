package cn.iocoder.yudao.module.store.controller.admin.map.vo;

import lombok.Data;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 房态聚合接口的响应 */
public final class RoomStatusVOs {

    private RoomStatusVOs() {
    }

    @Data
    public static class StoreRoomStatus {
        /** 服务端业务时间（UTC 毫秒），前端据此计算开台时长 */
        private long serverTime;
        private int overtimeMinutes;
        private int settleStaleMinutes;
        /** 基础状态 → 包房数 */
        private Map<String, Integer> summary = new LinkedHashMap<>();
        private List<RoomStatus> rooms = new ArrayList<>();
    }

    @Data
    public static class RoomStatus {
        private Long roomId;
        private String roomNo;
        private String roomName;
        private String roomType;
        private Integer seatCount;
        private Long floorId;
        private Integer floorNo;
        private String floorName;
        private Long areaId;
        /** 基础状态：见 RoomStatusService.BASE_* */
        private String baseStatus;
        /** 叠加标记：见 RoomStatusService.OVERLAY_* */
        private List<String> overlays = new ArrayList<>();
        // ---- 占用中才有 ----
        private Long sessionId;
        private Long occupyingSessionId;
        private String sessionStatus;
        private Long billId;
        private Integer guestCount;
        /** 开台时间（UTC 毫秒） */
        private Long openedAt;
        private Long openMinutes;
        private Long estimatedDue;
        private Long paidAmount;
        private String currency;
    }

}
