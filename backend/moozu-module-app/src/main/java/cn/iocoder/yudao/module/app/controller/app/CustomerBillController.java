package cn.iocoder.yudao.module.app.controller.app;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.app.service.CustomerQueryService;
import cn.iocoder.yudao.module.app.service.CustomerSelfCheckoutService;
import cn.iocoder.yudao.module.app.service.MiniTokenService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.annotation.security.PermitAll;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

/** 顾客 - 账单（/app-api/trade/bill/my 只读、/self-checkout 自助结账；tenant-id 头 + room-token 头） */
@Tag(name = "顾客 - 账单")
@RestController
@RequestMapping("/trade/bill")
@Validated
@PermitAll
public class CustomerBillController {

    @Resource
    private CustomerQueryService customerQueryService;
    @Resource
    private MiniTokenService miniTokenService;
    @Resource
    private CustomerSelfCheckoutService customerSelfCheckoutService;

    @GetMapping("/my")
    @Operation(summary = "本包房当前消费的账单（明细只追加、冲销为负数行；不含计价过程与收款方式）")
    public CommonResult<CustomerQueryService.MyBill> my(
            @RequestHeader(value = MiniTokenService.HEADER_ROOM, required = false) String roomToken) {
        MiniTokenService.RoomPrincipal p = miniTokenService.requireRoom(roomToken);
        CustomerQueryService.MyBill bill = customerQueryService.myBill(p);
        bill.setSelfCheckoutEnabled(customerSelfCheckoutService.enabled(p));
        return success(bill);
    }

    @PostMapping("/self-checkout")
    @Operation(summary = "顾客自助结账：与店员开始结账同一套计价（房费、低消、折扣）并冻结应收，之后用 /app-api/wx-pay/prepay 付款；"
            + "门店须开启 trade.selfCheckout.enabled；有进行中的钟、待确认加钟、未出品点单时拒绝；已在结账中幂等返回")
    public CommonResult<CustomerSelfCheckoutService.Result> selfCheckout(
            @RequestHeader(value = MiniTokenService.HEADER_ROOM, required = false) String roomToken) {
        return success(customerSelfCheckoutService.selfCheckout(miniTokenService.requireRoom(roomToken)));
    }

}
