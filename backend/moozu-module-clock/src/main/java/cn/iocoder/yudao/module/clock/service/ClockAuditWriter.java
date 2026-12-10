package cn.iocoder.yudao.module.clock.service;

import cn.iocoder.yudao.module.clock.dal.dataobject.ClockAuditDO;
import cn.iocoder.yudao.module.clock.dal.dataobject.ClockOrderDO;
import cn.iocoder.yudao.module.clock.dal.mysql.ClockAuditMapper;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/** 写钟房防飞单审计（只追加；调用方负责事务） */
@Component
public class ClockAuditWriter {

    @Resource
    private ClockAuditMapper auditMapper;

    public ClockAuditDO write(ClockOrderDO order, Long extensionId, String eventType, LocalDateTime at, Long operator,
                              String detail) {
        ClockAuditDO a = new ClockAuditDO();
        a.setOrderId(order.getId());
        a.setExtensionId(extensionId);
        a.setTechnicianId(order.getTechnicianId());
        a.setEventType(eventType);
        a.setBusinessDate(order.getBusinessDate());
        a.setOccurredAtUtc(at);
        a.setOperatorUserId(operator);
        a.setDetail(detail != null && detail.length() > 512 ? detail.substring(0, 512) : detail);
        auditMapper.insert(a);
        return a;
    }

}
