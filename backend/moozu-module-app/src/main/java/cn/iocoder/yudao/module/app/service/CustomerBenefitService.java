package cn.iocoder.yudao.module.app.service;

import cn.iocoder.yudao.module.app.service.MiniTokenService.MemberPrincipal;
import cn.iocoder.yudao.module.app.service.MiniTokenService.RoomPrincipal;
import cn.iocoder.yudao.module.marketing.benefit.MemberBenefitCheckoutService;
import cn.iocoder.yudao.module.marketing.dal.dataobject.MktCouponDO;
import cn.iocoder.yudao.module.marketing.dal.dataobject.MktCouponTemplateDO;
import cn.iocoder.yudao.module.marketing.service.MktCouponService;
import cn.iocoder.yudao.module.member.service.BrandMemberCardService;
import cn.iocoder.yudao.module.member.service.BrandMemberPointsService;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.WineDepositDO;
import cn.iocoder.yudao.module.roomsvc.service.WineService;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillItemDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomSessionDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.SvAccountDO;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomSessionMapper;
import cn.iocoder.yudao.module.trade.service.TradeClock;
import cn.iocoder.yudao.module.trade.service.session.RoomSessionService;
import cn.iocoder.yudao.module.trade.service.sv.StoredValueService;
import jakarta.annotation.Resource;
import lombok.Data;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.app.enums.MiniAppErrorCodes.*;

/**
 * 顾客侧只读权益与自助操作（Q3，接营销 N、会员、交易、包房服务 L 的真实数据）：
 * <ul>
 *     <li>我的资产：储值（本店币种账户，需在包房内）、次卡、积分、券 —— 只看登录会员自己的</li>
 *     <li>我的存酒：本店、本会员寄存的酒（取酒走呼叫服务员）</li>
 *     <li>把自己绑到本包房当前消费（会话已绑别的会员时拒绝，不允许顶替）</li>
 *     <li>结账中用自己的券：登录会员须就是本单绑定的会员</li>
 * </ul>
 */
@Service
public class CustomerBenefitService {

    @Resource
    private StoredValueService storedValueService;
    @Resource
    private BrandMemberCardService brandMemberCardService;
    @Resource
    private BrandMemberPointsService brandMemberPointsService;
    @Resource
    private MktCouponService mktCouponService;
    @Resource
    private MemberBenefitCheckoutService memberBenefitCheckoutService;
    @Resource
    private WineService wineService;
    @Resource
    private RoomSessionService roomSessionService;
    @Resource
    private RoomSessionMapper roomSessionMapper;
    @Resource
    private cn.iocoder.yudao.module.app.dal.mysql.MiniRoomTokenMapper miniRoomTokenMapper;
    @Resource
    private TradeClock tradeClock;

    @Data
    public static class StoredValueView {
        private String currency;
        private long principal;
        private long bonus;
        private long total;
    }

    @Data
    public static class CardView {
        private Long id;
        private String name;
        private String status;
        private int remainingTimes;
        private int totalTimes;
        private LocalDateTime expiresAtUtc;
    }

    @Data
    public static class PointsView {
        private long balance;
        private long available;
        private Long nextExpiringPoints;
        private LocalDate nextExpiringOn;
    }

    @Data
    public static class CouponView {
        private Long id;
        private String couponNo;
        private String name;
        private String couponType;
        private Long faceValue;
        private Long minSpend;
        private String currency;
        private String status;
        private LocalDateTime expiresAtUtc;
    }

    @Data
    public static class Assets {
        private Long memberId;
        /** 不在包房内（无 room-token）时为空：储值账户按门店币种区分 */
        private StoredValueView storedValue;
        private List<CardView> cards = new ArrayList<>();
        private PointsView points;
        private List<CouponView> coupons = new ArrayList<>();
    }

    @Data
    public static class WineView {
        private Long id;
        private String depositNo;
        private String productName;
        private String unit;
        private Integer quantity;
        private Integer remaining;
        private LocalDate expireDate;
        private String status;
    }

    @Data
    public static class BindResult {
        private Long sessionId;
        private Long memberId;
    }

    private static Long requireMemberId(MemberPrincipal m) {
        if (m.memberId() == null) {
            throw exception(MEMBER_NOT_REGISTERED);
        }
        return m.memberId();
    }

    public Assets assets(MemberPrincipal m, RoomPrincipal room) {
        Long memberId = requireMemberId(m);
        Assets a = new Assets();
        a.setMemberId(memberId);
        if (room != null) {
            SvAccountDO acc = room.inStore(() -> storedValueService.getAccount(memberId));
            if (acc != null) {
                StoredValueView sv = new StoredValueView();
                sv.setCurrency(acc.getCurrency());
                sv.setPrincipal(nz(acc.getPrincipalBalance()));
                sv.setBonus(nz(acc.getBonusBalance()));
                sv.setTotal(sv.getPrincipal() + sv.getBonus());
                a.setStoredValue(sv);
            }
        }
        for (BrandMemberCardService.CardDetail d : brandMemberCardService.listByMember(memberId)) {
            CardView c = new CardView();
            c.setId(d.getCard().getId());
            c.setName(d.getCard().getCardName());
            c.setStatus(d.getCard().getStatus());
            c.setRemainingTimes(d.getRemainingTimes());
            c.setTotalTimes(d.getTotalTimes());
            c.setExpiresAtUtc(d.getCard().getExpiresAtUtc());
            a.getCards().add(c);
        }
        BrandMemberPointsService.Summary s = brandMemberPointsService.summary(memberId,
                LocalDate.ofInstant(tradeClock.now(), ZoneOffset.UTC));
        PointsView p = new PointsView();
        p.setBalance(s.getBalance());
        p.setAvailable(s.getAvailable());
        p.setNextExpiringPoints(s.getNextExpiringPoints());
        p.setNextExpiringOn(s.getNextExpiringOn());
        a.setPoints(p);
        Map<Long, MktCouponTemplateDO> templates = new HashMap<>();
        for (MktCouponDO c : mktCouponService.listByMember(memberId)) {
            MktCouponTemplateDO t = templates.computeIfAbsent(c.getTemplateId(), mktCouponService::validateTemplate);
            CouponView v = new CouponView();
            v.setId(c.getId());
            v.setCouponNo(c.getCouponNo());
            v.setName(t.getName());
            v.setCouponType(t.getCouponType());
            v.setFaceValue(t.getFaceValue());
            v.setMinSpend(t.getMinSpend());
            v.setCurrency(t.getCurrency());
            v.setStatus(c.getStatus());
            v.setExpiresAtUtc(c.getExpiresAtUtc());
            a.getCoupons().add(v);
        }
        return a;
    }

    /** 本店、本会员寄存的酒（会员编号必填：不带会员编号的查询会查出全店，绝不能走到） */
    public List<WineView> wines(MemberPrincipal m, RoomPrincipal room) {
        Long memberId = requireMemberId(m);
        return room.inStore(() -> wineService.search(memberId, null, null, null).stream().map(w -> {
            WineDepositDO d = w.getWine();
            WineView v = new WineView();
            v.setId(d.getId());
            v.setDepositNo(d.getDepositNo());
            v.setProductName(d.getProductName());
            v.setUnit(d.getUnit());
            v.setQuantity(d.getQuantity());
            v.setRemaining(d.getRemaining());
            v.setExpireDate(d.getExpireDate());
            v.setStatus(d.getStatus());
            return v;
        }).toList());
    }

    /** 把登录会员绑到本包房当前消费（开台中）；已绑本人幂等，已绑他人拒绝 */
    public BindResult bindMember(MemberPrincipal m, RoomPrincipal room) {
        Long memberId = requireMemberId(m);
        return room.inStore(() -> {
            RoomSessionDO session = roomSessionMapper.selectById(room.sessionId());
            if (session == null || !"OPEN".equals(session.getStatus())) {
                throw exception(ROOM_NOT_OPEN);
            }
            if (session.getMemberId() != null && !session.getMemberId().equals(memberId)) {
                throw exception(SESSION_MEMBER_TAKEN);
            }
            if (session.getMemberId() == null) {
                roomSessionService.bindMember(room.sessionId(), memberId);
            }
            // 扫码时还没登录 / 没建档的顾客：令牌补记会员，点歌控制等"本单绑定的会员"权限立即生效（不用重新扫码）
            if (room.memberId() == null) {
                miniRoomTokenMapper.attachMember(room.tokenId(), m.tokenId(), memberId, m.openId());
            }
            BindResult r = new BindResult();
            r.setSessionId(room.sessionId());
            r.setMemberId(memberId);
            return r;
        });
    }

    /** 结账中用券（登录会员须是本单绑定的会员；幂等键按会话令牌隔离） */
    public CustomerQueryService.BillItemView redeemCoupon(MemberPrincipal m, RoomPrincipal room, Long couponId,
                                                          String idempotencyKey) {
        Long memberId = requireMemberId(m);
        return room.inStore(() -> {
            RoomSessionDO session = roomSessionMapper.selectById(room.sessionId());
            if (session == null || !memberId.equals(session.getMemberId())) {
                throw exception(NOT_MY_SESSION);
            }
            BillItemDO it = memberBenefitCheckoutService.redeemCoupon(room.sessionId(), couponId,
                    "c" + Long.toString(room.tokenId(), 36) + ":" + idempotencyKey); // 落库键 ≤ 64：前缀 15 + 令牌 ≤ 14 + 前端键 ≤ 32
            CustomerQueryService.BillItemView v = new CustomerQueryService.BillItemView();
            v.setId(it.getId());
            v.setItemType(it.getItemType());
            v.setName(it.getName());
            v.setQuantity(it.getQuantity());
            v.setUnitPrice(it.getUnitPrice());
            v.setAmount(it.getAmount());
            return v;
        });
    }

    private static long nz(Long v) {
        return v == null ? 0 : v;
    }

}
