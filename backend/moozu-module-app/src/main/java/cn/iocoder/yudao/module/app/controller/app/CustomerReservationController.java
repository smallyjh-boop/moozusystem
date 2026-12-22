package cn.iocoder.yudao.module.app.controller.app;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.app.service.CustomerReservationPayService;
import cn.iocoder.yudao.module.app.service.MiniPayService;
import cn.iocoder.yudao.module.app.service.MiniRateLimiter;
import cn.iocoder.yudao.module.app.service.MiniTokenService;
import cn.iocoder.yudao.module.app.service.MiniTokenService.MemberPrincipal;
import cn.iocoder.yudao.module.app.service.ReservationNoticeService;
import cn.iocoder.yudao.module.roomsvc.service.OnlineReservationService;
import cn.iocoder.yudao.module.roomsvc.service.OnlineReservationService.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.annotation.security.PermitAll;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.Data;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.module.app.enums.MiniAppErrorCodes.RESERVATION_NEED_PHONE;

/**
 * 顾客 - 自助预订（/app-api/reservation/*，tenant-id 头 + member-token 头；不需要在包房里）。
 * 顾客身份只取自登录令牌；看门店和可订时段只要登录（不要手机号），下单才要手机号（全局账号）。
 */
@Tag(name = "顾客 - 自助预订")
@RestController
@RequestMapping("/reservation")
@Validated
@PermitAll
public class CustomerReservationController {

    private static final Duration MINUTE = Duration.ofMinutes(1);

    @Resource
    private OnlineReservationService onlineReservationService;
    @Resource
    private CustomerReservationPayService customerReservationPayService;
    @Resource
    private ReservationNoticeService reservationNoticeService;
    @Resource
    private MiniTokenService miniTokenService;
    @Resource
    private MiniRateLimiter miniRateLimiter;

    @Data
    public static class CreateReq {
        @NotNull private Long storeId;
        @NotBlank @Size(max = 32) private String roomType;
        /** 门店当地时间，取自可订时段的 startLocal */
        @NotNull private LocalDateTime startLocal;
        @Min(1) @Max(200) private int guestCount;
        @Size(max = 32) private String guestName;
        @Size(max = 200) private String remark;
        @NotBlank @Size(max = 40) @Pattern(regexp = "^[A-Za-z0-9_-]+$") private String idempotencyKey;
    }

    @Data
    public static class IdReq {
        @NotNull private Long reservationId;
    }

    @GetMapping("/stores")
    @Operation(summary = "本品牌开放线上预订的门店")
    public CommonResult<List<StoreView>> stores(@RequestHeader(value = MiniTokenService.HEADER_MEMBER, required = false) String token) {
        read(token);
        return success(onlineReservationService.stores());
    }

    @GetMapping("/availability")
    @Operation(summary = "某天、某人数的可订时段与房型（只返回有房 / 紧张 / 已满）")
    public CommonResult<AvailabilityView> availability(
            @RequestHeader(value = MiniTokenService.HEADER_MEMBER, required = false) String token,
            @RequestParam("storeId") Long storeId,
            @RequestParam(value = "date", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(value = "guests", defaultValue = "2") @Min(1) @Max(200) int guests) {
        MemberPrincipal p = read(token);
        return success(onlineReservationService.availability(storeId, date, guests, p.accountId()));
    }

    @PostMapping("/create")
    @Operation(summary = "预订（系统自动确认；重复提交同一幂等键返回同一单）。depositStatus = PENDING 时须在时限内付定金")
    public CommonResult<MyReservation> create(@RequestHeader(value = MiniTokenService.HEADER_MEMBER, required = false) String token,
                                              @Valid @RequestBody CreateReq req) {
        MemberPrincipal p = write(token);
        if (p.accountId() == null) {
            throw exception(RESERVATION_NEED_PHONE);
        }
        MyReservation r = onlineReservationService.create(new Guest(p.accountId(), p.memberId(), p.openId()),
                new CreateCmd(req.getStoreId(), req.getRoomType(), req.getStartLocal(), req.getGuestCount(), req.getGuestName(),
                        req.getRemark()), req.getIdempotencyKey(), customerReservationPayService::canPay);
        return success(r);
    }

    /** 顾客在成功页授权订阅消息之后前端调用：有额度了再发"预订成功"，不然要等下一次定时扫描 */
    @PostMapping("/notify")
    @Operation(summary = "授权订阅消息后触发一次通知（没有可发的就什么都不做）")
    public CommonResult<Boolean> notify(@RequestHeader(value = MiniTokenService.HEADER_MEMBER, required = false) String token,
                                        @Valid @RequestBody IdReq req) {
        MemberPrincipal p = write(token);
        MyReservation r = onlineReservationService.get(p.accountId(), req.getReservationId());
        reservationNoticeService.notifyNow(r.getStore().getStoreId(), r.getId());
        return success(true);
    }

    @GetMapping("/mine")
    @Operation(summary = "我的预订（本品牌所有门店，最近 50 条）")
    public CommonResult<List<MyReservation>> mine(
            @RequestHeader(value = MiniTokenService.HEADER_MEMBER, required = false) String token) {
        return success(onlineReservationService.mine(read(token).accountId()));
    }

    @GetMapping("/get")
    @Operation(summary = "预订详情（只能看自己的）")
    public CommonResult<MyReservation> get(@RequestHeader(value = MiniTokenService.HEADER_MEMBER, required = false) String token,
                                           @RequestParam("id") Long id) {
        return success(onlineReservationService.get(read(token).accountId(), id));
    }

    @PostMapping("/cancel")
    @Operation(summary = "取消自己的预订（开始时间之前；定金按门店规则退或没收）")
    public CommonResult<MyReservation> cancel(@RequestHeader(value = MiniTokenService.HEADER_MEMBER, required = false) String token,
                                              @Valid @RequestBody IdReq req) {
        MemberPrincipal p = write(token);
        MyReservation r = onlineReservationService.cancel(p.accountId(), req.getReservationId());
        reservationNoticeService.notifyNow(r.getStore().getStoreId(), r.getId());
        return success(r);
    }

    @PostMapping("/deposit/prepay")
    @Operation(summary = "付定金：返回 uni.requestPayment 调起参数（金额由后端按预订定金）")
    public CommonResult<MiniPayService.PrepayResult> prepay(
            @RequestHeader(value = MiniTokenService.HEADER_MEMBER, required = false) String token, @Valid @RequestBody IdReq req) {
        return success(customerReservationPayService.prepay(write(token), req.getReservationId()));
    }

    @GetMapping("/deposit/order")
    @Operation(summary = "定金支付单状态（调起支付后轮询；没有支付单返回空）")
    public CommonResult<MiniPayService.OrderView> order(
            @RequestHeader(value = MiniTokenService.HEADER_MEMBER, required = false) String token,
            @RequestParam("reservationId") Long reservationId) {
        return success(customerReservationPayService.order(read(token), reservationId));
    }

    /** 查询类：每 IP 每分钟 240 次（移动网络多人共用出口 IP，放宽）、每人每分钟 60 次 */
    private MemberPrincipal read(String token) {
        miniRateLimiter.checkIp("rsv-read", 240, MINUTE);
        MemberPrincipal p = miniTokenService.requireMember(token);
        miniRateLimiter.check("rsv-read:" + p.tenantId() + ":" + p.openId(), 60, MINUTE);
        return p;
    }

    /** 写入类：每 IP 每分钟 120 次、每人每分钟 20 次 */
    private MemberPrincipal write(String token) {
        miniRateLimiter.checkIp("rsv-write", 120, MINUTE);
        MemberPrincipal p = miniTokenService.requireMember(token);
        miniRateLimiter.check("rsv-write:" + p.tenantId() + ":" + p.openId(), 20, MINUTE);
        return p;
    }

}
