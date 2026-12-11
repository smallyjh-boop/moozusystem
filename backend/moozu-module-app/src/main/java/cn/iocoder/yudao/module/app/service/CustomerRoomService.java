package cn.iocoder.yudao.module.app.service;

import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.module.app.dal.dataobject.MiniSceneDO;
import cn.iocoder.yudao.module.app.service.MiniTokenService.MemberPrincipal;
import cn.iocoder.yudao.module.app.service.MiniTokenService.RoomPrincipal;
import cn.iocoder.yudao.module.device.service.GatewayGuestPassService;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreFloorDO;
import cn.iocoder.yudao.module.store.dal.mysql.RoomMapper;
import cn.iocoder.yudao.module.store.dal.mysql.StoreFloorMapper;
import cn.iocoder.yudao.module.store.service.store.StoreService;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomOccupancyDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomSessionDO;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomOccupancyMapper;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomSessionMapper;
import cn.iocoder.yudao.module.trade.service.guard.StoreLeaseWriteGuard;
import jakarta.annotation.Resource;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.app.enums.MiniAppErrorCodes.*;

/**
 * 扫码进包房：包房码 scene → 包房 → 当前开台会话 → 签发顾客会话令牌。
 * 包房没开台时不签发（返回"未开台"），顾客只能操作签发时的那个会话。
 *
 * <p>G2 断网自动切换：同时返回断网点单凭证与签发凭证的网关的店内地址 {@code offlineGatewayUrl}（只给私网地址）。
 * 门店网关已离线（租约心跳不新鲜）而云端没有该包房的当前会话（网关断网后本地开台，云端还不知道）时，
 * 不签发会话令牌，只返回包房级断网点单凭证 + 网关地址（{@code offlineOnly = true}），顾客端直接走网关点单。
 */
@Service
@Slf4j
public class CustomerRoomService {

    /** 断网点单凭证最长有效期；实际取 min(顾客会话令牌过期, 本值)，会话结束后网关按会话不符拒绝 */
    static final long OFFLINE_PASS_MAX_HOURS = 24;

    @Resource
    private MiniSceneService miniSceneService;
    @Resource
    private MiniTokenService miniTokenService;
    @Resource
    private RoomMapper roomMapper;
    @Resource
    private StoreFloorMapper storeFloorMapper;
    @Resource
    private RoomOccupancyMapper roomOccupancyMapper;
    @Resource
    private RoomSessionMapper roomSessionMapper;
    @Resource
    private StoreService storeService;
    @Resource
    private GatewayGuestPassService gatewayGuestPassService;
    @Resource
    private ObjectProvider<StoreLeaseWriteGuard> roomLeaseWriteGuards;

    @Data
    public static class RoomInfo {
        private Long storeId;
        private String storeName;
        private String currency;
        private String timezone;
        private Long roomId;
        private String roomNo;
        private String roomName;
        private Long floorId;
        private Integer floorNo;
        private String floorName;
        private Long sessionId;
        private Long openMinutes;
        /** 是否已关联会员（登录后扫码） */
        private boolean member;
    }

    @Data
    public static class EnterResult {
        private String roomToken;
        private LocalDateTime expiresAtUtc;
        private RoomInfo room;
        /**
         * 断网点单凭证（G1）：门店网关断网时，顾客连店内 Wi-Fi 在网关点单须带上（请求头 X-Guest-Pass），
         * 只能给本包房当前会话点单；门店没有登记网关时为空
         */
        private String offlinePass;
        /** 签发凭证的网关的店内访问地址（G2，私网，如 http://192.168.1.2:8090）；没有凭证或网关没上报时为空 */
        private String offlineGatewayUrl;
        /**
         * 只能断网点单（G2）：门店网关离线、云端没有该包房会话（断网后才开台）。此时没有 roomToken / 会话编号，
         * offlinePass 是包房级凭证，顾客端直接到网关点单
         */
        private boolean offlineOnly;
        /**
         * 门店网关已离线时额外给的包房级凭证（G2）：网关可能已离线结账并本地重新开台（云端的会话已过时），
         * 顾客端把它与 offlinePass 用逗号连起来放进 X-Guest-Pass，网关依次尝试
         */
        private String offlineRoomPass;
    }

    public EnterResult enter(String scene, MemberPrincipal member) {
        MiniSceneService.Resolved r = miniSceneService.resolve(scene);
        if (!MiniSceneDO.TYPE_ROOM.equals(r.sceneType())) {
            throw exception(SCENE_TYPE_MISMATCH, r.sceneType());
        }
        return StoreUtils.execute(r.storeId(), () -> {
            RoomDO room = roomMapper.selectById(r.roomId());
            if (room == null) {
                throw exception(SCENE_ROOM_NOT_EXISTS);
            }
            RoomOccupancyDO active = roomOccupancyMapper.selectOne(new LambdaQueryWrapperX<RoomOccupancyDO>()
                    .eq(RoomOccupancyDO::getActiveRoomId, room.getId()));
            RoomSessionDO session = active == null ? null : roomSessionMapper.selectById(active.getSessionId());
            if (session == null || !MiniTokenService.isActive(session)) {
                EnterResult offline = offlineOnly(r.storeId(), room);
                if (offline != null) {
                    return offline;
                }
                throw exception(ROOM_NOT_OPEN);
            }
            MiniTokenService.Issued issued = miniTokenService.issueRoomToken(r.storeId(), room.getId(), session.getId(),
                    r.sceneId(), member);
            EnterResult result = new EnterResult();
            result.setRoomToken(issued.token());
            result.setExpiresAtUtc(issued.expiresAtUtc());
            result.setRoom(info(r.storeId(), room, session, member != null && member.memberId() != null));
            GatewayGuestPassService.Issued pass = offlinePass(room.getId(), session.getId(), issued.expiresAtUtc());
            if (pass != null) {
                result.setOfflinePass(pass.pass());
                result.setOfflineGatewayUrl(pass.gatewayUrl());
                if (gatewayOffline()) {
                    GatewayGuestPassService.Issued roomPass = roomPass(room.getId());
                    result.setOfflineRoomPass(roomPass == null ? null : roomPass.pass());
                }
            }
            return result;
        });
    }

    /** 断网点单凭证：签发失败不影响扫码进入 */
    private GatewayGuestPassService.Issued offlinePass(Long roomId, Long sessionId, LocalDateTime tokenExpiresAtUtc) {
        LocalDateTime cap = miniTokenService.nowUtc().plusHours(OFFLINE_PASS_MAX_HOURS);
        LocalDateTime exp = tokenExpiresAtUtc == null || tokenExpiresAtUtc.isAfter(cap) ? cap : tokenExpiresAtUtc;
        try {
            return gatewayGuestPassService.issueForSession(roomId, sessionId, exp.toInstant(ZoneOffset.UTC).toEpochMilli());
        } catch (RuntimeException e) {
            log.warn("[offlinePass] 断网点单凭证签发失败 room={} session={}：{}", roomId, sessionId, e.getMessage());
            return null;
        }
    }

    /**
     * 包房没有云端会话时（G2）：门店网关已离线 → 网关可能断网后本地开了台，签发包房级凭证 + 网关地址；
     * 网关在线 / 没有网关 / 网关没上报私网地址 → null（照常"未开台"）
     */
    private EnterResult offlineOnly(Long storeId, RoomDO room) {
        if (!gatewayOffline()) {
            return null;
        }
        GatewayGuestPassService.Issued pass = roomPass(room.getId());
        if (pass == null || pass.gatewayUrl() == null) {
            return null;
        }
        EnterResult result = new EnterResult();
        result.setOfflineOnly(true);
        result.setOfflinePass(pass.pass());
        result.setOfflineGatewayUrl(pass.gatewayUrl());
        result.setExpiresAtUtc(LocalDateTime.ofEpochSecond(pass.expiresAtMs() / 1000, 0, ZoneOffset.UTC));
        result.setRoom(info(storeId, room, null, false));
        return result;
    }

    /** 门店网关已离线（持租约、心跳不新鲜；口径同顾客直连写入守卫） */
    private boolean gatewayOffline() {
        if (roomLeaseWriteGuards == null) {
            return false;
        }
        for (StoreLeaseWriteGuard g : roomLeaseWriteGuards) {
            if (g.isGatewayOffline()) {
                return true;
            }
        }
        return false;
    }

    private GatewayGuestPassService.Issued roomPass(Long roomId) {
        try {
            // 签发时间用真实时钟：网关时钟锚定云端轮询返回的服务器时间（不受调试时钟影响）
            return gatewayGuestPassService.issueRoomPass(roomId, System.currentTimeMillis());
        } catch (RuntimeException e) {
            log.warn("[offlinePass] 包房级断网点单凭证签发失败 room={}：{}", roomId, e.getMessage());
            return null;
        }
    }

    /** 当前包房信息（令牌已校验） */
    public RoomInfo info(RoomPrincipal p) {
        return p.inStore(() -> info(p.storeId(), roomMapper.selectById(p.roomId()),
                roomSessionMapper.selectById(p.sessionId()), p.memberId() != null));
    }

    private RoomInfo info(Long storeId, RoomDO room, RoomSessionDO session, boolean member) {
        RoomInfo info = new RoomInfo();
        StoreDO store = storeService.getStore(storeId);
        info.setStoreId(storeId);
        if (store != null) {
            info.setStoreName(store.getName());
            info.setCurrency(store.getCurrency());
            info.setTimezone(store.getTimezone());
        }
        info.setRoomId(room.getId());
        info.setRoomNo(room.getRoomNo());
        info.setRoomName(room.getName());
        info.setFloorId(room.getFloorId());
        StoreFloorDO floor = room.getFloorId() == null ? null : storeFloorMapper.selectById(room.getFloorId());
        if (floor != null) {
            info.setFloorNo(floor.getFloorNo());
            info.setFloorName(floor.getName());
        }
        info.setSessionId(session == null ? null : session.getId());
        if (session != null && session.getOpenedAtUtc() != null) {
            info.setOpenMinutes(Math.max(0, Duration.between(session.getOpenedAtUtc(), miniTokenService.nowUtc()).toMinutes()));
        }
        info.setMember(member);
        return info;
    }

}
