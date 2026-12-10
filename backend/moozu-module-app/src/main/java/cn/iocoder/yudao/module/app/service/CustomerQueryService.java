package cn.iocoder.yudao.module.app.service;

import cn.iocoder.yudao.module.app.service.MiniTokenService.RoomPrincipal;
import cn.iocoder.yudao.module.store.dal.dataobject.FloorMapLocatorDO;
import cn.iocoder.yudao.module.store.service.map.FloorMapService;
import cn.iocoder.yudao.module.store.service.map.PublishedFloorMap;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillItemDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillPaymentDO;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomSessionMapper;
import cn.iocoder.yudao.module.trade.service.bill.BillService;
import jakarta.annotation.Resource;
import lombok.Data;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.app.enums.MiniAppErrorCodes.ROOM_TOKEN_INVALID;

/**
 * 顾客只读查询：顾客版楼层地图、定位码、本会话账单。全部在会话令牌的门店上下文里执行，只返回顾客可见字段。
 */
@Service
public class CustomerQueryService {

    @Resource
    private FloorMapService floorMapService;
    @Resource
    private BillService billService;
    @Resource
    private RoomSessionMapper roomSessionMapper;

    // ==================== 地图 ====================

    /** 门店所有楼层的顾客版地图（不含员工元素、不含任何包房状态） */
    public List<PublishedFloorMap> floorMaps(RoomPrincipal p) {
        return p.inStore(() -> floorMapService.listPublished(PublishedFloorMap.AUDIENCE_CUSTOMER));
    }

    @Data
    public static class LocatorView {
        private String code;
        private String name;
        private Long floorId;
        private Integer x;
        private Integer y;
        private Integer headingDeg;
        private PublishedFloorMap map;
    }

    public LocatorView resolveLocator(RoomPrincipal p, String code) {
        return p.inStore(() -> {
            Map<String, Object> r = floorMapService.resolveLocator(code);
            FloorMapLocatorDO l = (FloorMapLocatorDO) r.get("locator");
            LocatorView v = new LocatorView();
            v.setCode(l.getCode());
            v.setName(l.getName());
            v.setFloorId(l.getFloorId());
            v.setX(l.getX());
            v.setY(l.getY());
            v.setHeadingDeg(l.getHeadingDeg());
            v.setMap((PublishedFloorMap) r.get("map"));
            return v;
        });
    }

    // ==================== 账单（只读） ====================

    @Data
    public static class BillItemView {
        private Long id;
        private String itemType;
        private String name;
        private Integer quantity;
        private Long unitPrice;
        private Long amount;
        private Long reversesItemId;
    }

    @Data
    public static class MyBill {
        private Long sessionId;
        private Long billId;
        private String status;
        private String currency;
        /** 开始结账后才有（房费在结账时由规则引擎生成） */
        private Long amountDue;
        /** 明细合计（含冲销，未结账时的预估） */
        private long itemsTotal;
        private long paidAmount;
        private boolean memberBound;
        private List<BillItemView> items = new ArrayList<>();
        /** 已付款笔数（不返回付款方式细节） */
        private int paymentCount;
        /** 门店是否开启顾客自助结账（trade.selfCheckout.enabled；E4） */
        private boolean selfCheckoutEnabled;
    }

    /** 本会话账单：明细只追加（冲销为负数行）；不返回计价过程、规则版本、收款方式 */
    public MyBill myBill(RoomPrincipal p) {
        return p.inStore(() -> {
            BillDO bill = billService.getBillBySession(p.sessionId());
            if (bill == null) {
                throw exception(ROOM_TOKEN_INVALID);
            }
            MyBill b = new MyBill();
            b.setSessionId(p.sessionId());
            b.setBillId(bill.getId());
            b.setStatus(bill.getStatus());
            b.setCurrency(bill.getCurrency());
            b.setAmountDue("SETTLING".equals(bill.getStatus()) || "PAID".equals(bill.getStatus()) ? bill.getAmountDue() : null);
            b.setPaidAmount(bill.getPaidAmount() == null ? 0 : bill.getPaidAmount());
            b.setMemberBound(roomSessionMapper.selectById(p.sessionId()).getMemberId() != null);
            long total = 0;
            for (BillItemDO it : billService.getItems(p.sessionId())) {
                BillItemView v = new BillItemView();
                v.setId(it.getId());
                v.setItemType(it.getItemType());
                v.setName(it.getName());
                v.setQuantity(it.getQuantity());
                v.setUnitPrice(it.getUnitPrice());
                v.setAmount(it.getAmount());
                v.setReversesItemId(it.getReversesItemId());
                b.getItems().add(v);
                total += it.getAmount() == null ? 0 : it.getAmount();
            }
            b.setItemsTotal(total);
            List<BillPaymentDO> payments = billService.getPayments(bill.getId());
            b.setPaymentCount(payments.size());
            return b;
        });
    }

}
