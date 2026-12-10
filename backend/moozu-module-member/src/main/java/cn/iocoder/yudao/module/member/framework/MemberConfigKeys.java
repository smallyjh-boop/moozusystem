package cn.iocoder.yudao.module.member.framework;

import cn.iocoder.yudao.module.member.enums.MemberScope;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinition;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinition.ConfigLevel;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinitionProvider;
import cn.iocoder.yudao.module.store.service.config.RuleCategories;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

/** 会员模块登记的配置项（配置注册表，架构方案 9.2） */
@Component
public class MemberConfigKeys implements ConfigDefinitionProvider {

    /** 会员通用范围：储值与会员权益（等级折扣）在哪些门店可用。会员是品牌级，只允许品牌层设置 */
    public static final String SCOPE = "member.scope";

    @Override
    public List<ConfigDefinition> configDefinitions() {
        return List.of(ConfigDefinition.ofEnum(SCOPE, MemberScope.BRAND, Set.of(ConfigLevel.BRAND),
                "会员（moozu-module-member）",
                "会员通用范围：BRAND 全品牌通用；HOME_STORE 储值与会员权益仅限开卡门店（其他门店按散客计价、不能用储值）")
                .withMeta(RuleCategories.MEMBER, "会员通用范围", "46")
                .withOptions("BRAND", "全品牌通用", "HOME_STORE", "只在开卡门店"));
    }

}
