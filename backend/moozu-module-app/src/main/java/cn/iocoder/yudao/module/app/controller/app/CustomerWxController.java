package cn.iocoder.yudao.module.app.controller.app;

import cn.iocoder.yudao.module.app.service.MiniPayService;
import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.app.framework.MiniAppProperties;
import cn.iocoder.yudao.module.app.service.CustomerAuthService;
import cn.iocoder.yudao.module.app.service.MiniMessageService;
import cn.iocoder.yudao.module.app.service.MiniTokenService;
import cn.iocoder.yudao.module.app.wechat.WxMiniClient;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.annotation.security.PermitAll;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.Data;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

/**
 * 顾客 - 微信小程序登录、手机号授权、订阅消息授权（/app-api/wx/*，必须带 tenant-id 头）。
 * 不走芋道的 OAuth2 用户体系：顾客令牌是本模块自己的令牌（请求头 member-token），见 {@link MiniTokenService}。
 */
@Tag(name = "顾客 - 微信小程序登录")
@RestController
@RequestMapping("/wx")
@Validated
@PermitAll
public class CustomerWxController {

    @Resource
    private CustomerAuthService customerAuthService;
    @Resource
    private MiniTokenService miniTokenService;
    @Resource
    private MiniMessageService miniMessageService;
    @Resource
    private MiniAppProperties miniAppProperties;
    @Resource
    private WxMiniClient miniWxClient;
    @Resource
    private MiniPayService miniPayService;

    @Data
    public static class CodeReq {
        @NotBlank @Size(max = 128) private String code;
    }

    @Data
    public static class SubscribeReq {
        @NotEmpty @Size(max = 10) private List<@NotBlank @Size(max = 32) String> templateKeys;
    }

    @GetMapping("/config")
    @Operation(summary = "小程序配置：AppID、微信接口 / 支付是否模拟、订阅消息模板（用途 → 模板编号）")
    public CommonResult<Map<String, Object>> config() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("appId", miniWxClient.appId());
        m.put("wechatChannel", miniWxClient.channel());
        m.put("payGateway", miniPayService.gatewayCode());
        m.put("templates", miniMessageService.templates());
        m.put("h5EntryUrl", miniAppProperties.getH5EntryUrl());
        return success(m);
    }

    @PostMapping("/login")
    @Operation(summary = "小程序登录：wx.login 的 code → 顾客登录令牌；新用户 needPhone = true")
    public CommonResult<CustomerAuthService.LoginResult> login(@Valid @RequestBody CodeReq req) {
        return success(customerAuthService.login(req.getCode()));
    }

    @PostMapping("/phone")
    @Operation(summary = "手机号授权：getPhoneNumber 的 code → 绑定全局账号 → 本品牌会员（按配置自动建档）")
    public CommonResult<CustomerAuthService.LoginResult> phone(
            @RequestHeader(value = MiniTokenService.HEADER_MEMBER, required = false) String memberToken,
            @Valid @RequestBody CodeReq req) {
        return success(customerAuthService.bindPhone(miniTokenService.requireMember(memberToken), req.getCode()));
    }

    @PostMapping("/logout")
    @Operation(summary = "退出登录（吊销顾客登录令牌）")
    public CommonResult<Boolean> logout(@RequestHeader(value = MiniTokenService.HEADER_MEMBER, required = false) String memberToken) {
        customerAuthService.logout(miniTokenService.requireMember(memberToken));
        return success(true);
    }

    @GetMapping("/member/me")
    @Operation(summary = "我的会员档案（脱敏）")
    public CommonResult<CustomerAuthService.MemberView> me(
            @RequestHeader(value = MiniTokenService.HEADER_MEMBER, required = false) String memberToken) {
        return success(customerAuthService.me(miniTokenService.requireMember(memberToken)));
    }

    @PostMapping("/subscribe/accept")
    @Operation(summary = "上报订阅消息授权（wx.requestSubscribeMessage 里用户点了允许的模板用途）；返回各模板剩余额度")
    public CommonResult<Map<String, Integer>> accept(
            @RequestHeader(value = MiniTokenService.HEADER_MEMBER, required = false) String memberToken,
            @Valid @RequestBody SubscribeReq req) {
        return success(miniMessageService.accept(miniTokenService.requireMember(memberToken).openId(), req.getTemplateKeys()));
    }

}
