package cn.iocoder.yudao.module.device.service;

import cn.iocoder.yudao.module.device.dal.dataobject.DeviceDO;

/**
 * 设备来轮询了（Spring 应用事件，同步发布，HTTP 长轮询开始时；已验签、已在设备所属的租户 / 门店上下文）。
 * 业务模块可借此对该设备做惰性收敛（如 G3 出品单：重发已下发但网关还没确认的出品单）。监听方不得抛异常、应快速返回。
 */
public record DevicePolledEvent(DeviceDO device) {
}
