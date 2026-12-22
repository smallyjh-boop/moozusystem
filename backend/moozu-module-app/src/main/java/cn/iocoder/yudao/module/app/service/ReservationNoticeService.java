package cn.iocoder.yudao.module.app.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.ReservationDO;
import cn.iocoder.yudao.module.roomsvc.dal.mysql.ReservationMapper;
import cn.iocoder.yudao.module.roomsvc.framework.SvcConfigKeys;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
import cn.iocoder.yudao.module.store.enums.RoomTypeEnum;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 线上预订的顾客通知（小程序订阅消息）：预订成功 → 即将到店 → 取消。
 * 一次性订阅一次授权只能发一条，所以三种通知各用一个模板，顾客下单时一次弹窗同时授权；没配置的模板退回用"预订提醒"。
 * 进度记在预订的 notice_state：先条件更新占住再发，下单 / 付款 / 取消当场触发与定时任务补发不会重复。
 */
@Slf4j
@Service
public class ReservationNoticeService {

    public static final String TPL_SUCCESS = "RESERVATION_SUCCESS";
    public static final String TPL_CANCELLED = "RESERVATION_CANCELLED";

    private static final String BOOKED = "BOOKED";
    private static final String REMINDED = "REMINDED";
    private static final String CANCELLED = "CANCELLED";
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final String PAGE = "pages-customer/my-reservations";

    @Resource
    private ReservationMapper appReservationMapper;
    @Resource
    private StoreMapper appStoreMapper;
    @Resource
    private MoozuConfigService moozuConfigService;
    @Resource
    private MiniMessageService miniMessageService;
    @Resource
    private MiniTokenService miniTokenService;

    /** 某预订当场检查一次该发什么（切到预订所在门店）；失败只记日志 */
    public void notifyNow(Long storeId, Long reservationId) {
        try {
            StoreUtils.execute(storeId, () -> {
                ReservationDO r = appReservationMapper.selectById(reservationId);
                if (r != null) {
                    step(r, appStoreMapper.selectById(storeId), soonMinutes());
                }
            });
        } catch (RuntimeException e) {
            log.warn("[app] 预订 {} 通知失败：{}", reservationId, e.getMessage());
        }
    }

    /** 本店扫描（门店上下文） */
    public int scan(StoreDO store) {
        int soon = soonMinutes();
        int n = 0;
        for (ReservationDO r : appReservationMapper.selectNoticePending(miniTokenService.nowUtc().minusDays(1))) {
            try {
                n += step(r, store, soon) ? 1 : 0;
            } catch (RuntimeException e) {
                log.warn("[app] 预订 {} 通知失败：{}", r.getId(), e.getMessage());
            }
        }
        return n;
    }

    private int soonMinutes() {
        return moozuConfigService.getInt(SvcConfigKeys.RESERVATION_SOON_MINUTES);
    }

    /** 推进一步；返回是否发了通知 */
    private boolean step(ReservationDO r, StoreDO store, int soon) {
        if (!ReservationDO.SOURCE_MINI_APP.equals(r.getSource()) || StrUtil.isBlank(r.getOpenId())) {
            return false;
        }
        String state = StrUtil.nullToEmpty(r.getNoticeState());
        if (ReservationDO.CANCELLED.equals(r.getStatus())) {
            return !CANCELLED.equals(state) && advance(r, state, CANCELLED)
                    && send(r, store, TPL_CANCELLED, cancelText(r));
        }
        boolean confirmed = ReservationDO.BOOKED.equals(r.getStatus()) && !ReservationDO.DEPOSIT_PENDING.equals(r.getDepositStatus());
        if (!confirmed) {
            return false;
        }
        if (state.isEmpty()) {
            return advance(r, state, BOOKED) && send(r, store, TPL_SUCCESS, "已为您留房，请按时到店");
        }
        LocalDateTime now = miniTokenService.nowUtc();
        LocalDateTime remindAt = r.getStartUtc().minusMinutes(soon);
        if (!BOOKED.equals(state) || soon <= 0 || now.isBefore(remindAt) || !now.isBefore(r.getStartUtc())) {
            return false;
        }
        // 临近开始才订的，刚收到"预订成功"，不再重复提醒
        boolean justBooked = r.getBookedAtUtc() != null && r.getBookedAtUtc().isAfter(remindAt.minusMinutes(10));
        return advance(r, state, REMINDED) && !justBooked
                && send(r, store, MiniMessageService.RESERVATION_REMIND,
                "最晚保留到 " + local(store, r.getHoldUntilUtc()).substring(11));
    }

    private boolean advance(ReservationDO r, String from, String to) {
        return appReservationMapper.advanceNotice(r.getId(), from, to, r.getStatus()) == 1;
    }

    private boolean send(ReservationDO r, StoreDO store, String templateKey, String note) {
        // 预订成功 / 取消的模板没配置时退回用"预订提醒"模板
        String template = StrUtil.isBlank(miniMessageService.templates().get(templateKey))
                ? MiniMessageService.RESERVATION_REMIND : templateKey;
        Map<String, String> data = new LinkedHashMap<>();
        data.put("thing1", StrUtil.maxLength(store.getName(), 17));
        data.put("time2", local(store, r.getStartUtc()));
        data.put("thing3", StrUtil.maxLength(typeLabel(r.getRoomType()) + "，" + r.getGuestCount() + " 人", 17));
        data.put("thing4", StrUtil.maxLength(note, 17));
        long booked = r.getBookedAtUtc() == null ? 0 : r.getBookedAtUtc().toEpochSecond(ZoneOffset.UTC);
        miniMessageService.send(r.getOpenId(), template, PAGE + "?id=" + r.getId() + "&brand=" + r.getTenantId(), data,
                "rsv:" + r.getId() + ":" + templateKey + ":" + booked);
        return true;
    }

    private static String cancelText(ReservationDO r) {
        String why = switch (StrUtil.nullToEmpty(r.getCancelType())) {
            case ReservationDO.CANCEL_UNPAID -> "未付定金，已自动释放";
            case ReservationDO.CANCEL_STORE_CLOSED -> "门店暂停营业，已取消";
            default -> "预订已取消";
        };
        return ReservationDO.DEPOSIT_REFUNDED.equals(r.getDepositStatus()) ? why + "，定金退回" : why;
    }

    private static String typeLabel(String roomType) {
        try {
            return RoomTypeEnum.valueOf(roomType).getLabel();
        } catch (IllegalArgumentException e) {
            return roomType;
        }
    }

    private static String local(StoreDO store, LocalDateTime utc) {
        return utc.atZone(ZoneOffset.UTC).withZoneSameInstant(ZoneId.of(store.getTimezone())).format(TIME);
    }

}
