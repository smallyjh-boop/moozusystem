package cn.iocoder.yudao.module.clock.controller.admin.vo;

import cn.iocoder.yudao.framework.common.pojo.PageParam;
import lombok.Data;
import lombok.EqualsAndHashCode;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDate;

/**
 * 钟单分页（门店级：门店由 store-id 请求头决定，只能查当前门店）。条件都可选：
 * 营业日区间（只填一个即单日）、技师、状态（DISPATCHED / IN_SERVICE / FINISHED / CANCELLED，ACTIVE = 进行中）、包房。
 */
@Data
@EqualsAndHashCode(callSuper = true)
public class ClockOrderPageReqVO extends PageParam {
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate businessDateFrom;
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate businessDateTo;
    private Long technicianId;
    private String status;
    private Long roomId;
}
