package cn.iocoder.yudao.module.app.controller.app;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.app.service.CustomerBenefitService;
import cn.iocoder.yudao.module.app.service.MiniTokenService;
import cn.iocoder.yudao.module.app.service.CustomerQueryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.annotation.security.PermitAll;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

/**
 * 顾客 - 我的权益与自助（/app-api/customer/*，tenant-id 头 + member-token；涉及门店的再带 room-token）。
 * 会员一律取自 member-token，门店 / 会话一律取自 room-token，不收客户端传的会员、门店、会话编号。
 */
@Tag(name = "顾客 - 我的权益")
@RestController
@RequestMapping("/customer")
@Validated
@PermitAll
public class CustomerBenefitController {

    @Resource
    private CustomerBenefitService customerBenefitService;
    @Resource
    private MiniTokenService miniTokenService;

    @Data
    public static class RedeemCouponReq {
        @NotNull private Long couponId;
        @NotBlank @Size(max = 32) private String idempotencyKey;
    }

    @GetMapping("/member/assets")
    @Operation(summary = "我的资产：储值（在包房内时，按本店币种）、次卡、积分、券")
    public CommonResult<CustomerBenefitService.Assets> assets(
            @RequestHeader(value = MiniTokenService.HEADER_MEMBER, required = false) String memberToken,
            @RequestHeader(value = MiniTokenService.HEADER_ROOM, required = false) String roomToken) {
        return success(customerBenefitService.assets(miniTokenService.requireMember(memberToken),
                roomToken == null || roomToken.isBlank() ? null : miniTokenService.requireRoom(roomToken)));
    }

    @GetMapping("/wine/list")
    @Operation(summary = "我在本店寄存的酒（取酒请呼叫服务员）")
    public CommonResult<List<CustomerBenefitService.WineView>> wines(
            @RequestHeader(value = MiniTokenService.HEADER_MEMBER, required = false) String memberToken,
            @RequestHeader(value = MiniTokenService.HEADER_ROOM, required = false) String roomToken) {
        return success(customerBenefitService.wines(miniTokenService.requireMember(memberToken),
                miniTokenService.requireRoom(roomToken)));
    }

    @PostMapping("/room/bind-member")
    @Operation(summary = "把我（登录会员）绑到本包房当前消费（开台中；已绑他人时拒绝）")
    public CommonResult<CustomerBenefitService.BindResult> bindMember(
            @RequestHeader(value = MiniTokenService.HEADER_MEMBER, required = false) String memberToken,
            @RequestHeader(value = MiniTokenService.HEADER_ROOM, required = false) String roomToken) {
        return success(customerBenefitService.bindMember(miniTokenService.requireMember(memberToken),
                miniTokenService.requireRoom(roomToken)));
    }

    @PostMapping("/bill/redeem-coupon")
    @Operation(summary = "结账中用我的券（账单须已开始结账，我须是本单绑定的会员）")
    public CommonResult<CustomerQueryService.BillItemView> redeemCoupon(
            @RequestHeader(value = MiniTokenService.HEADER_MEMBER, required = false) String memberToken,
            @RequestHeader(value = MiniTokenService.HEADER_ROOM, required = false) String roomToken,
            @Valid @RequestBody RedeemCouponReq req) {
        return success(customerBenefitService.redeemCoupon(miniTokenService.requireMember(memberToken),
                miniTokenService.requireRoom(roomToken), req.getCouponId(), req.getIdempotencyKey()));
    }

}
