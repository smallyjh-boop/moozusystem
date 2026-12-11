package cn.iocoder.yudao.module.roomsvc.service;

import cn.iocoder.yudao.module.roomsvc.dal.dataobject.SvcOrderDO;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.SvcTicketDO;

/**
 * 出品单打印扩展点：由打印 / 设备模块实现（如经设备通道把 printer.print 事件下发给门店网关的 ESC/POS 打印机）。
 * 没有实现时出品单只进档口待出品列表（吧台 / 厨房屏幕轮询 /service/ticket/list）。
 *
 * 在点单事务提交后调用，失败不影响点单（出品单保持 PENDING，可在列表里补打）。实现应快速返回（异步下发）。
 */
public interface SvcTicketPrinter {

    /**
     * @return 打印任务号（写入出品单 printer_ref 并标记 PRINTED）；返回 null 表示没有可用打印机或异步确认，保持待出品
     *         （异步确认的实现用 {@link SvcOrderService#markTicketDispatched} 记任务号、打印端回报后
     *         {@link SvcOrderService#confirmTicketPrinted}）
     */
    String print(SvcTicketDO ticket);

    /**
     * 带点单的打印（G3）：实现可按点单幂等键去重（门店网关同一点单键 + 档口只打一张，顾客在线超时又经网关下单时不出两张）。
     * 默认转 {@link #print(SvcTicketDO)}。重放（网关已打印）的点单不会调用。
     */
    default String print(SvcTicketDO ticket, SvcOrderDO order) {
        return print(ticket);
    }

}
