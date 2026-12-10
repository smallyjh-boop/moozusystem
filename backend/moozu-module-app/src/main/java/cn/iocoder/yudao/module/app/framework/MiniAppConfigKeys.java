package cn.iocoder.yudao.module.app.framework;

import cn.iocoder.yudao.module.store.service.config.ConfigDefinition;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinitionProvider;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinition.ConfigLevel;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinition.ConfigType;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

/** 顾客侧 app-api 登记的配置项（配置注册表，架构方案 9.2） */
@Component
public class MiniAppConfigKeys implements ConfigDefinitionProvider {

    private static final String OWNER = "顾客侧 app-api（moozu-module-app）";

    /** 小程序登录 / 手机号授权时，本品牌还没有会员档案是否自动建档 */
    public static final String MEMBER_AUTO_REGISTER = "app.member.autoRegister";

    @Override
    public List<ConfigDefinition> configDefinitions() {
        return List.of(new ConfigDefinition(MEMBER_AUTO_REGISTER, ConfigType.BOOL, "true", Set.of(ConfigLevel.BRAND),
                null, null, null, OWNER,
                "小程序登录（已绑定手机号）或授权手机号时，本品牌还没有会员档案：true 自动建档（来源 MINI_APP）；false 只登录不建档，需到前台开卡"));
    }

}
