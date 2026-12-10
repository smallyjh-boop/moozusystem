package cn.iocoder.yudao.module.trade.service.bill;

import cn.iocoder.yudao.framework.common.pojo.PageParam;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomDO;
import cn.iocoder.yudao.module.store.dal.mysql.RoomMapper;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomOccupancyDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomSessionDO;
import cn.iocoder.yudao.module.trade.dal.mysql.BillMapper;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomOccupancyMapper;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomSessionMapper;
import jakarta.annotation.Resource;
import lombok.Data;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 账单只读查询（B2）：本店按营业日（可选状态、包房）分页列出账单，给收银各页（退款 / 团购 / 支付单 / 打印）选账单用。
 * 只读，不改任何收款逻辑；门店级（门店上下文由拦截器过滤）。
 */
@Service
public class BillQueryService {

    @Resource
    private BillMapper billMapper;
    @Resource
    private RoomSessionMapper sessionMapper;
    @Resource
    private RoomOccupancyMapper occupancyMapper;
    @Resource
    private RoomMapper roomMapper;

    /** 账单列表行：账单头 + 包房（最后所在的包房）+ 会话状态 / 会员 / 开台时间 */
    @Data
    public static class BillRow {
        private Long id;
        private Long sessionId;
        private LocalDate businessDate;
        private String currency;
        private String status;
        private Long amountDue;
        private Long paidAmount;
        private LocalDateTime settleStartedAtUtc;
        private LocalDateTime paidAtUtc;
        private Long roomId;
        private String roomNo;
        private String roomName;
        private String sessionStatus;
        private Long memberId;
        private LocalDateTime openedAtUtc;
        private Long mergedIntoSessionId;
    }

    public PageResult<BillRow> page(LocalDate businessDate, String status, Long roomId, PageParam page) {
        Collection<Long> sessionFilter = null;
        if (roomId != null) {
            // 当天的会话里，在这个包房有过占用段的（含转入 / 转出）
            List<Long> daySessions = sessionMapper.selectListByBusinessDate(businessDate).stream()
                    .map(RoomSessionDO::getId).toList();
            sessionFilter = daySessions.isEmpty() ? List.of() : occupancyMapper.selectListBySessions(daySessions).stream()
                    .filter(o -> roomId.equals(o.getRoomId())).map(RoomOccupancyDO::getSessionId)
                    .collect(Collectors.toCollection(LinkedHashSet::new));
        }
        PageResult<BillDO> bills = billMapper.selectPageByBusinessDate(page, businessDate, status, sessionFilter);
        if (bills.getList().isEmpty()) {
            return new PageResult<>(List.of(), bills.getTotal());
        }
        List<Long> sessionIds = bills.getList().stream().map(BillDO::getSessionId).distinct().toList();
        Map<Long, RoomSessionDO> sessions = sessionMapper.selectByIds(sessionIds).stream()
                .collect(Collectors.toMap(RoomSessionDO::getId, Function.identity()));
        // 每个会话最后一个占用段的包房
        Map<Long, RoomOccupancyDO> lastSegment = new HashMap<>();
        for (RoomOccupancyDO o : occupancyMapper.selectListBySessions(sessionIds)) {
            lastSegment.merge(o.getSessionId(), o, (a, b) -> b.getStartAtUtc().isAfter(a.getStartAtUtc()) ? b : a);
        }
        Set<Long> roomIds = lastSegment.values().stream().map(RoomOccupancyDO::getRoomId).collect(Collectors.toSet());
        Map<Long, RoomDO> rooms = roomIds.isEmpty() ? Map.of() : roomMapper.selectByIds(roomIds).stream()
                .collect(Collectors.toMap(RoomDO::getId, Function.identity()));
        List<BillRow> rows = new ArrayList<>();
        for (BillDO b : bills.getList()) {
            BillRow r = new BillRow();
            r.setId(b.getId());
            r.setSessionId(b.getSessionId());
            r.setBusinessDate(b.getBusinessDate());
            r.setCurrency(b.getCurrency());
            r.setStatus(b.getStatus());
            r.setAmountDue(b.getAmountDue());
            r.setPaidAmount(b.getPaidAmount());
            r.setSettleStartedAtUtc(b.getSettleStartedAtUtc());
            r.setPaidAtUtc(b.getPaidAtUtc());
            RoomSessionDO s = sessions.get(b.getSessionId());
            if (s != null) {
                r.setSessionStatus(s.getStatus());
                r.setMemberId(s.getMemberId());
                r.setOpenedAtUtc(s.getOpenedAtUtc());
                r.setMergedIntoSessionId(s.getMergedIntoSessionId());
            }
            RoomOccupancyDO seg = lastSegment.get(b.getSessionId());
            if (seg != null) {
                r.setRoomId(seg.getRoomId());
                RoomDO room = rooms.get(seg.getRoomId());
                if (room != null) {
                    r.setRoomNo(room.getRoomNo());
                    r.setRoomName(room.getName());
                }
            }
            rows.add(r);
        }
        return new PageResult<>(rows, bills.getTotal());
    }

}
