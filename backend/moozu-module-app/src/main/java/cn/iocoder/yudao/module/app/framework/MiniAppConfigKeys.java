package cn.iocoder.yudao.module.app.framework;

import cn.iocoder.yudao.module.store.service.config.ConfigDefinition;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinition.ConfigLevel;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinitionProvider;
import cn.iocoder.yudao.module.store.service.config.RuleCategories;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

import static cn.iocoder.yudao.module.store.service.config.RuleCategories.CUSTOMER;

/** 顾客侧 app-api 登记的配置项（配置注册表，架构方案 9.2；规则确认单分类"顾客端小程序"） */
@Component
public class MiniAppConfigKeys implements ConfigDefinitionProvider {

    private static final String OWNER = "顾客侧 app-api（moozu-module-app）";

    /** 小程序登录 / 手机号授权时，本品牌还没有会员档案是否自动建档 */
    public static final String MEMBER_AUTO_REGISTER = "app.member.autoRegister";
    /** 多人扫码同一包房时，谁能切歌、删歌、置顶、控制播放 */
    public static final String KARAOKE_CONTROL_PERMISSION = "karaoke.guest.controlPermission";

    /** 顾客在小程序账单页自助结账（E4，PRODUCT-DECISIONS 第 36 条以后项） */
    public static final String SELF_CHECKOUT_ENABLED = "trade.selfCheckout.enabled";

    /** 顾客点歌控制权限（PRODUCT-DECISIONS 第 55 条） */
    public enum KaraokeControlPermission {
        /** 扫码进入本包房的每个人都能切歌、删歌（行业通行） */
        ALL,
        /** 只有绑定到本单的会员能切歌、删歌、置顶、控制播放；其他人只能点歌 */
        BOUND_MEMBER
    }

    @Override
    public List<ConfigDefinition> configDefinitions() {
        return List.of(
                ConfigDefinition.ofBool(MEMBER_AUTO_REGISTER, true, Set.of(ConfigLevel.BRAND), OWNER,
                                "小程序登录（已绑定手机号）或授权手机号时，本品牌还没有会员档案：true 自动建档（来源 MINI_APP）；false 只登录不建档，需到前台开卡")
                        .withMeta(CUSTOMER, "小程序登录自动建会员档案", "")
                        .withOptions("true", "自动建档", "false", "到前台开卡"),
                ConfigDefinition.ofEnum(KARAOKE_CONTROL_PERMISSION, KaraokeControlPermission.ALL,
                                Set.of(ConfigLevel.BRAND, ConfigLevel.STORE), OWNER,
                                "多人扫码同一包房：ALL 每个人都能切歌、删歌、置顶、控制播放；BOUND_MEMBER 只有绑定本单的会员能做这些，其他人只能点歌和查看。员工端不受影响")
                        .withMeta(CUSTOMER, "多人扫码点歌权限", "55")
                        .withOptions("ALL", "人人可切歌删歌", "BOUND_MEMBER", "只有绑定本单的会员"),
                ConfigDefinition.ofBool(SELF_CHECKOUT_ENABLED, false, Set.of(ConfigLevel.BRAND, ConfigLevel.STORE), OWNER,
                                "顾客自助结账：true 顾客可在小程序账单页自己\"开始结账\"（与店员同一套计价：房费、低消、折扣）后直接小程序支付；"
                                        + "有进行中的钟、待确认加钟、未出品的点单时拒绝。false 须店员先开始结账")
                        .withMeta(RuleCategories.CASHIER, "顾客自助结账", "36")
                        .withOptions("false", "须店员开始结账", "true", "顾客可自助结账"));
    }

}
