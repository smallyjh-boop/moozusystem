package cn.iocoder.yudao.module.audit.service.report;

import cn.iocoder.yudao.module.audit.dal.dataobject.AnomalyEventDO;
import cn.iocoder.yudao.module.audit.dal.dataobject.SensitiveOpLogDO;
import cn.iocoder.yudao.module.audit.dal.dataobject.StoreDailyDimDO;
import cn.iocoder.yudao.module.audit.dal.dataobject.StoreDailyReportDO;
import cn.iocoder.yudao.module.audit.framework.AuditConfigKeys;
import cn.iocoder.yudao.module.clock.dal.dataobject.ClockCommissionDO;
import cn.iocoder.yudao.module.clock.dal.dataobject.ClockOrderDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.*;
import cn.iocoder.yudao.module.trade.service.bill.BillService;
import cn.iocoder.yudao.module.trade.service.session.RoomSessionService;
import lombok.Data;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

/**
 * 营业日报计算（纯函数，输入是已按门店 + 营业日取出的源数据）。口径：
 * <ul>
 *     <li>营收 = 营业日内已结清（PAID）账单的应收；收款方式 = 这些账单的成功收款</li>
 *     <li>退款 = 已结账账单的原路退款（负数收款行），按 report.daily.refundMode 归属营业日；净营业额 = 营收 − 退款（NONE 不冲减）</li>
 *     <li>品类 = 明细类型（并入的会话的明细计入目标账单）；冲销行计入被冲销明细的品类（净额）</li>
 *     <li>包房 = 账单按主会话最后所在包房归属；利用率 = 营业日窗口内占用分钟 / 窗口分钟（按包房、按门店）</li>
 *     <li>技师 = 已下钟的钟单（钟数、写账金额、实际分钟）+ 提成存档</li>
 *     <li>会员 = 已结清账单的会话绑定了会员</li>
 * </ul>
 */
public final class DailyReportCalculator {

    private static final Set<String> MANUAL_VOIDABLE = Set.of(BillService.TYPE_PRODUCT, BillService.TYPE_SERVICE,
            BillService.TYPE_ADJUST);

    private DailyReportCalculator() {
    }

    /** 计算输入 */
    @Data
    public static class Input {
        private LocalDate businessDate;
        private String currency;
        private LocalDateTime dayStartUtc;
        private LocalDateTime dayEndUtc;
        /** 生成时刻（未结束的占用段截到此刻） */
        private LocalDateTime nowUtc;
        private List<BillDO> bills = List.of();
        /** 结清账单及并入它们的账单的全部明细 */
        private List<BillItemDO> items = List.of();
        private List<BillPaymentDO> payments = List.of();
        private List<RoomSessionDO> sessions = List.of();
        /** 并入结清账单的会话（可能不在当天会话列表里） */
        private List<RoomSessionDO> mergedSessions = List.of();
        /** 结清账单主会话的占用段（归属包房用） */
        private List<RoomOccupancyDO> billSegments = List.of();
        /** 与营业日窗口有交集的全部占用段（利用率用） */
        private List<RoomOccupancyDO> windowSegments = List.of();
        /** 启用包房：编号 → 名称 */
        private Map<Long, String> rooms = Map.of();
        private List<ClockOrderDO> clockOrders = List.of();
        private List<ClockCommissionDO> commissions = List.of();
        /** 技师编号 → 展示名 */
        private Map<Long, String> technicianNames = Map.of();
        /** 会员编号 → 等级编码（null 表示无等级） */
        private Map<Long, String> memberLevels = Map.of();
        private int songCount;
        private List<AnomalyEventDO> anomalies = List.of();
        private List<SensitiveOpLogDO> sensitiveOps = List.of();
        private int cancelOverrideCount;
        /** 退款口径（配置 report.daily.refundMode），默认退款当天冲减 */
        private AuditConfigKeys.RefundRevenueMode refundMode = AuditConfigKeys.RefundRevenueMode.REFUND_DAY;
        /** 按口径归属到本营业日的退款（负数收款行，原路退款冲正）；NONE 时为本营业日发生的退款 */
        private List<BillPaymentDO> refunds = List.of();
    }

    public record Output(StoreDailyReportDO report, List<StoreDailyDimDO> dims) {
    }

    public static Output calculate(Input in) {
        StoreDailyReportDO r = new StoreDailyReportDO();
        r.setBusinessDate(in.getBusinessDate());
        r.setCurrency(in.getCurrency());
        r.setDayStartUtc(in.getDayStartUtc());
        r.setDayEndUtc(in.getDayEndUtc());
        Map<String, StoreDailyDimDO> dims = new LinkedHashMap<>();

        // ---------- 账单 ----------
        List<BillDO> paid = in.getBills().stream().filter(b -> "PAID".equals(b.getStatus())).toList();
        Set<Long> paidIds = new HashSet<>();
        paid.forEach(b -> paidIds.add(b.getId()));
        long revenue = paid.stream().mapToLong(BillDO::getAmountDue).sum();
        r.setRevenue(revenue);
        r.setPaidAmount(paid.stream().mapToLong(BillDO::getPaidAmount).sum());
        r.setPaidBillCount(paid.size());
        r.setUnpaidBillCount((int) in.getBills().stream()
                .filter(b -> "OPEN".equals(b.getStatus()) || "SETTLING".equals(b.getStatus())).count());
        r.setAvgBill(paid.isEmpty() ? 0 : revenue / paid.size());
        // 已结账退款（第 32 条）：账单不动，按配置口径冲减净营业额
        long refunds = in.getRefunds().stream().filter(p -> "SUCCESS".equals(p.getStatus()) && p.getAmount() < 0)
                .mapToLong(p -> -p.getAmount()).sum();
        r.setRefundAmount(refunds);
        r.setRefundMode(in.getRefundMode().name());
        r.setNetRevenue(in.getRefundMode() == AuditConfigKeys.RefundRevenueMode.NONE ? revenue : revenue - refunds);

        // ---------- 收款方式 ----------
        for (BillPaymentDO p : in.getPayments()) {
            if (!"SUCCESS".equals(p.getStatus()) || !paidIds.contains(p.getBillId())) {
                continue;
            }
            StoreDailyDimDO d = dim(dims, StoreDailyDimDO.PAY_METHOD, p.getMethod(), p.getMethod());
            d.setAmount(d.getAmount() + p.getAmount());
            d.setQty(d.getQty() + 1);
        }

        // ---------- 品类、折扣、冲销、赠送 ----------
        Map<Long, BillItemDO> byId = new HashMap<>();
        Set<Long> reversed = new HashSet<>();
        for (BillItemDO i : in.getItems()) {
            byId.put(i.getId(), i);
            if (i.getReversesItemId() != null) {
                reversed.add(i.getReversesItemId());
            }
        }
        long discount = 0;
        long voided = 0;
        int gifts = 0;
        for (BillItemDO i : in.getItems()) {
            String category = i.getItemType();
            if (BillService.TYPE_VOID.equals(i.getItemType())) {
                BillItemDO original = i.getReversesItemId() != null ? byId.get(i.getReversesItemId()) : null;
                category = original != null ? original.getItemType() : BillService.TYPE_VOID;
                if (original != null && MANUAL_VOIDABLE.contains(original.getItemType())) {
                    voided += Math.abs(i.getAmount());
                }
                if (original != null && (BillService.TYPE_DISCOUNT.equals(original.getItemType())
                        || (BillService.TYPE_ADJUST.equals(original.getItemType()) && original.getAmount() < 0))) {
                    discount -= i.getAmount(); // 冲销折扣（正数行）：折扣减少
                }
            } else {
                if (BillService.TYPE_DISCOUNT.equals(i.getItemType())
                        || (BillService.TYPE_ADJUST.equals(i.getItemType()) && i.getAmount() < 0)) {
                    discount -= i.getAmount();
                }
                if ((BillService.TYPE_PRODUCT.equals(i.getItemType()) || BillService.TYPE_SERVICE.equals(i.getItemType()))
                        && i.getUnitPrice() == 0 && !reversed.contains(i.getId())) {
                    gifts += i.getQuantity();
                }
            }
            StoreDailyDimDO d = dim(dims, StoreDailyDimDO.CATEGORY, category, category);
            d.setAmount(d.getAmount() + i.getAmount());
            d.setQty(d.getQty() + i.getQuantity()); // 冲销行数量为负，品类数量为净数量
        }
        r.setDiscountAmount(Math.max(0, discount));
        r.setVoidAmount(voided);
        r.setGiftCount(gifts);

        // ---------- 会话 ----------
        Map<Long, RoomSessionDO> sessionById = new HashMap<>();
        in.getSessions().forEach(s -> sessionById.put(s.getId(), s));
        in.getMergedSessions().forEach(s -> sessionById.putIfAbsent(s.getId(), s));
        r.setSessionCount((int) in.getSessions().stream().filter(s -> !RoomSessionService.CANCELLED.equals(s.getStatus())
                && !RoomSessionService.MERGED.equals(s.getStatus())).count());
        r.setCancelledSessionCount((int) in.getSessions().stream()
                .filter(s -> RoomSessionService.CANCELLED.equals(s.getStatus())).count());
        int guests = 0;
        for (BillDO b : paid) {
            RoomSessionDO s = sessionById.get(b.getSessionId());
            if (s != null && s.getGuestCount() != null) {
                guests += s.getGuestCount();
            }
            for (RoomSessionDO m : in.getMergedSessions()) {
                if (b.getSessionId().equals(m.getMergedIntoSessionId()) && m.getGuestCount() != null) {
                    guests += m.getGuestCount();
                }
            }
        }
        r.setGuestCount(guests);

        // ---------- 包房：营收归属 + 利用率 ----------
        Map<Long, RoomOccupancyDO> lastSegment = new HashMap<>();
        for (RoomOccupancyDO seg : in.getBillSegments()) {
            RoomOccupancyDO cur = lastSegment.get(seg.getSessionId());
            if (cur == null || seg.getStartAtUtc().isAfter(cur.getStartAtUtc())) {
                lastSegment.put(seg.getSessionId(), seg);
            }
        }
        for (BillDO b : paid) {
            RoomOccupancyDO seg = lastSegment.get(b.getSessionId());
            if (seg == null) {
                continue;
            }
            StoreDailyDimDO d = dim(dims, StoreDailyDimDO.ROOM, String.valueOf(seg.getRoomId()),
                    in.getRooms().getOrDefault(seg.getRoomId(), String.valueOf(seg.getRoomId())));
            d.setAmount(d.getAmount() + b.getAmountDue());
            d.setQty(d.getQty() + 1);
        }
        long windowMinutes = Math.max(1, Duration.between(in.getDayStartUtc(), in.getDayEndUtc()).toMinutes());
        LocalDateTime cap = in.getNowUtc().isBefore(in.getDayEndUtc()) ? in.getNowUtc() : in.getDayEndUtc();
        Map<Long, Long> occupiedSeconds = new HashMap<>();
        for (RoomOccupancyDO seg : in.getWindowSegments()) {
            LocalDateTime start = max(seg.getStartAtUtc(), in.getDayStartUtc());
            LocalDateTime end = min(seg.getEndAtUtc() != null ? seg.getEndAtUtc() : cap, in.getDayEndUtc());
            if (end.isAfter(start)) {
                occupiedSeconds.merge(seg.getRoomId(), Duration.between(start, end).getSeconds(), Long::sum);
            }
        }
        long totalMinutes = 0;
        for (Map.Entry<Long, String> room : in.getRooms().entrySet()) {
            long minutes = occupiedSeconds.getOrDefault(room.getKey(), 0L) / 60;
            totalMinutes += minutes;
            StoreDailyDimDO d = dim(dims, StoreDailyDimDO.ROOM, String.valueOf(room.getKey()), room.getValue());
            d.setMinutes(minutes);
            d.setRatioBps((int) (minutes * 10000 / windowMinutes));
        }
        r.setRoomCount(in.getRooms().size());
        r.setRoomOccupiedMinutes(totalMinutes);
        r.setRoomUtilizationBps(in.getRooms().isEmpty() ? 0
                : (int) (totalMinutes * 10000 / (windowMinutes * in.getRooms().size())));

        // ---------- 技师 ----------
        int clockCount = 0;
        long clockRevenue = 0;
        for (ClockOrderDO o : in.getClockOrders()) {
            if (!ClockOrderDO.FINISHED.equals(o.getStatus())) {
                continue;
            }
            clockCount++;
            long amount = o.getBillAmount() != null ? o.getBillAmount() : 0;
            clockRevenue += amount;
            StoreDailyDimDO d = dim(dims, StoreDailyDimDO.TECHNICIAN, String.valueOf(o.getTechnicianId()),
                    in.getTechnicianNames().getOrDefault(o.getTechnicianId(), String.valueOf(o.getTechnicianId())));
            d.setAmount(d.getAmount() + amount);
            d.setQty(d.getQty() + 1);
            d.setMinutes(d.getMinutes() + (o.getActualMinutes() != null ? o.getActualMinutes() : 0));
        }
        long commission = 0;
        for (ClockCommissionDO c : in.getCommissions()) {
            long amount = c.getCommissionAmount() != null ? c.getCommissionAmount() : 0;
            commission += amount;
            StoreDailyDimDO d = dim(dims, StoreDailyDimDO.TECHNICIAN, String.valueOf(c.getTechnicianId()),
                    in.getTechnicianNames().getOrDefault(c.getTechnicianId(), String.valueOf(c.getTechnicianId())));
            d.setExtraAmount(d.getExtraAmount() + amount);
        }
        r.setClockCount(clockCount);
        r.setClockRevenue(clockRevenue);
        r.setCommissionAmount(commission);

        // ---------- 会员 ----------
        int memberBills = 0;
        long memberRevenue = 0;
        Set<Long> members = new HashSet<>();
        Map<String, Set<Long>> levelMembers = new HashMap<>();
        for (BillDO b : paid) {
            RoomSessionDO s = sessionById.get(b.getSessionId());
            if (s == null || s.getMemberId() == null) {
                continue;
            }
            memberBills++;
            memberRevenue += b.getAmountDue();
            members.add(s.getMemberId());
            String level = in.getMemberLevels().getOrDefault(s.getMemberId(), null);
            String code = level == null ? "NONE" : level;
            StoreDailyDimDO d = dim(dims, StoreDailyDimDO.MEMBER_LEVEL, code, code);
            d.setAmount(d.getAmount() + b.getAmountDue());
            d.setQty(d.getQty() + 1);
            levelMembers.computeIfAbsent(code, k -> new HashSet<>()).add(s.getMemberId());
        }
        levelMembers.forEach((code, set) -> dims.get(StoreDailyDimDO.MEMBER_LEVEL + "|" + code).setExtraAmount((long) set.size()));
        r.setMemberBillCount(memberBills);
        r.setMemberRevenue(memberRevenue);
        r.setMemberCount(members.size());

        // ---------- 点歌、异常、授权 ----------
        r.setSongCount(in.getSongCount());
        r.setAnomalyCount(in.getAnomalies().size());
        r.setAnomalyHighCount((int) in.getAnomalies().stream().filter(a -> AnomalyEventDO.HIGH.equals(a.getLevel())).count());
        for (AnomalyEventDO a : in.getAnomalies()) {
            StoreDailyDimDO d = dim(dims, StoreDailyDimDO.ANOMALY_TYPE, a.getAnomalyType(), a.getAnomalyType());
            d.setQty(d.getQty() + 1);
            d.setAmount(d.getAmount() + (a.getAmount() != null ? a.getAmount() : 0));
            d.setMinutes(d.getMinutes() + (a.getMinutes() != null ? a.getMinutes() : 0));
        }
        r.setAuthCount((int) in.getSensitiveOps().stream().filter(o -> SensitiveOpLogDO.ALLOWED.equals(o.getResult())).count());
        r.setAuthDeniedCount((int) in.getSensitiveOps().stream().filter(o -> SensitiveOpLogDO.DENIED.equals(o.getResult())).count());
        r.setCancelOverrideCount(in.getCancelOverrideCount());

        List<StoreDailyDimDO> list = new ArrayList<>(dims.values());
        list.forEach(d -> d.setBusinessDate(in.getBusinessDate()));
        return new Output(r, list);
    }

    private static StoreDailyDimDO dim(Map<String, StoreDailyDimDO> dims, String type, String code, String name) {
        return dims.computeIfAbsent(type + "|" + code, k -> {
            StoreDailyDimDO d = new StoreDailyDimDO();
            d.setDimType(type);
            d.setDimCode(code == null ? "" : code.length() > 64 ? code.substring(0, 64) : code);
            d.setDimName(name == null ? null : name.length() > 128 ? name.substring(0, 128) : name);
            d.setAmount(0L);
            d.setQty(0);
            d.setMinutes(0L);
            d.setExtraAmount(0L);
            d.setRatioBps(0);
            return d;
        });
    }

    private static LocalDateTime max(LocalDateTime a, LocalDateTime b) {
        return a.isAfter(b) ? a : b;
    }

    private static LocalDateTime min(LocalDateTime a, LocalDateTime b) {
        return a.isBefore(b) ? a : b;
    }

}
