package cn.iocoder.yudao.module.app.controller.app;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.app.service.CustomerQueryService;
import cn.iocoder.yudao.module.app.service.MiniTokenService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.annotation.security.PermitAll;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

/** 顾客 - 只读账单（/app-api/trade/bill/my，tenant-id 头 + room-token 头） */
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

    @GetMapping("/my")
    @Operation(summary = "本包房当前消费的账单（明细只追加、冲销为负数行；不含计价过程与收款方式）")
    public CommonResult<CustomerQueryService.MyBill> my(
            @RequestHeader(value = MiniTokenService.HEADER_ROOM, required = false) String roomToken) {
        return success(customerQueryService.myBill(miniTokenService.requireRoom(roomToken)));
    }

}
