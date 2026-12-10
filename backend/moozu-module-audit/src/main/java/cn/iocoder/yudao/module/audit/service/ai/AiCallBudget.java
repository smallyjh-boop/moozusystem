package cn.iocoder.yudao.module.audit.service.ai;

/**
 * 大模型调用的额度与用量记录（每门店每日调用上限、token 用量、平台 AI 调用计量）。
 * 实现：{@link RedisAiCallBudget}；测试用假实现。
 */
public interface AiCallBudget {

    /**
     * 占用一次调用额度（调用前）。
     *
     * @param limit 每门店每日上限，<= 0 不限
     * @return false 表示今日已达上限，不应再调用
     */
    boolean tryAcquire(Long tenantId, Long storeId, int limit);

    /** 记录一次已计费的调用（拿到响应即算，不论结果是否被采用） */
    void recordUsage(Long tenantId, Long storeId, String model, long inputTokens, long outputTokens);

}
