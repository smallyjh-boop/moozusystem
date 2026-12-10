package cn.iocoder.yudao.module.audit.service.ai;

/**
 * 日报触达通道（最小接口）。正式的短信 / 企业微信 / 小程序订阅消息由营销触达模块提供；
 * 合并后可用适配器把本接口接到那边的统一触达通道。本模块只带一个模拟实现 {@link MockReportPushChannel}。
 */
public interface ReportPushChannel {

    String code();

    /**
     * @param tenantId 品牌
     * @param storeId  门店
     * @param target   推送对象（如门店经理）
     * @return 通道消息编号
     */
    String push(Long tenantId, Long storeId, String target, String title, String content);

}
