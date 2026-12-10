package cn.iocoder.yudao.module.member.enums;

/**
 * 会员通用范围（配置项 member.scope）：储值和会员权益在哪些门店可用。
 * 后续扩展 STORE_GROUP（指定门店集合，架构方案第 3 节"门店组"）。
 */
public enum MemberScope {
    /** 全品牌通用（默认） */
    BRAND,
    /** 仅开卡门店 */
    HOME_STORE;

    public boolean allows(Long homeStoreId, Long storeId) {
        return this == BRAND || (homeStoreId != null && homeStoreId.equals(storeId));
    }
}
