package cn.iocoder.yudao.module.store.api.quota;

/**
 * 品牌配额钩子（门店模块 → 平台模块的扩展点，由 moozu-module-platform 实现；没有实现时不做任何限制）。
 *
 * 约定（架构方案第 10.1、11 节）：
 * <ul>
 *     <li>新增门店是管理操作：超出订阅的门店配额直接拒绝（抛业务异常）</li>
 *     <li>包房数超配额<b>不阻断</b>：照常新增、照常开台，由平台记录超额并按天计超额费</li>
 * </ul>
 * 门店模块不依赖平台模块（平台模块依赖门店模块），避免循环依赖；调用都在品牌（租户）上下文中。
 */
public interface BrandQuotaHook {

    /**
     * 新增门店前调用（开店向导）。超出门店配额时抛业务异常。
     *
     * @param currentStoreCount 当前品牌已有门店数（不含将要新增的这一家）
     */
    void beforeCreateStore(long currentStoreCount);

    /**
     * 新增包房后调用（开店向导、新增包房），与新增包房同一事务。不得因超配额抛异常。
     *
     * @param storeId 包房所在门店
     * @param added   本次新增的包房数
     */
    void afterRoomsAdded(Long storeId, int added);

}
