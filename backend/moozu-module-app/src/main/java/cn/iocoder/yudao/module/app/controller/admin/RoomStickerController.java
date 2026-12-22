package cn.iocoder.yudao.module.app.controller.admin;

import cn.iocoder.yudao.framework.apilog.core.annotation.ApiAccessLog;
import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.store.core.aop.StoreRequired;
import cn.iocoder.yudao.module.app.service.MiniSceneService;
import cn.iocoder.yudao.module.app.service.RoomStickerService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;
import lombok.ToString;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

/**
 * 管理后台 - 包房二维码打印（门店级，需 store-id，I2）。
 * 取码用 POST：代登录排障令牌的写接口黑名单含本前缀，平台人员取不到码和 Wi-Fi 密码；返回内容不进访问日志（默认不记响应）。
 */
@Tag(name = "管理后台 - 包房二维码打印")
@RestController
@RequestMapping("/app/room-code")
@Validated
@StoreRequired
public class RoomStickerController {

    @Resource
    private RoomStickerService roomStickerService;
    @Resource
    private MiniSceneService miniSceneService;

    @Data
    public static class SheetReq {
        /** 一次最多 20 间（小程序码要逐个向微信取图），页面分批取 */
        @NotEmpty @Size(max = 20) private List<@NotNull Long> roomIds;
    }

    @Data
    public static class PrintedReq {
        @NotEmpty @Size(max = 500) private List<RoomStickerService.@NotNull Version> versions;
    }

    @Data
    public static class RoomReq {
        @NotNull private Long roomId;
    }

    /** 这里不加校验注解：注解校验失败会把被拒的值写进日志，统一在服务里校验 */
    @Data
    public static class WifiReq {
        private String ssid;
        private String security;
        /** null = 不改 */
        @ToString.Exclude
        private String password;
        private Boolean hidden;
    }

    @GetMapping("/overview")
    @Operation(summary = "包房贴纸概况：包房、上次打印、是否需要重打、断网码能不能印（不含任何码）")
    @PreAuthorize("@ss.hasPermission('app:room-code:query')")
    public CommonResult<RoomStickerService.Overview> overview() {
        return success(roomStickerService.overview());
    }

    @PostMapping("/sheet")
    @Operation(summary = "取贴纸内容（包房码、断网码、Wi-Fi）；重复取是同一个码")
    @PreAuthorize("@ss.hasPermission('app:room-code:print')")
    @ApiAccessLog(responseEnable = false)
    public CommonResult<RoomStickerService.Sheet> sheet(@Valid @RequestBody SheetReq req) {
        return success(roomStickerService.sheet(req.getRoomIds()));
    }

    @PostMapping("/printed")
    @Operation(summary = "记下贴纸已打印（按打印时的内容版本）")
    @PreAuthorize("@ss.hasPermission('app:room-code:print')")
    public CommonResult<Boolean> printed(@Valid @RequestBody PrintedReq req) {
        roomStickerService.markPrinted(req.getVersions());
        return success(true);
    }

    @PostMapping("/rotate")
    @Operation(summary = "更换包房码：旧码和扫旧码进来的顾客立即失效，需重新打印贴纸")
    @PreAuthorize("@ss.hasPermission('app:room-code:manage')")
    public CommonResult<Boolean> rotate(@Valid @RequestBody RoomReq req) {
        miniSceneService.revokeRoomCodes(req.getRoomId());
        return success(true);
    }

    @PostMapping("/wifi")
    @Operation(summary = "保存本店顾客 Wi-Fi（印在贴纸上）")
    @PreAuthorize("@ss.hasPermission('app:room-code:manage')")
    @ApiAccessLog(requestEnable = false, responseEnable = false, sanitizeKeys = {"ssid", "password"})
    public CommonResult<RoomStickerService.WifiView> wifi(@RequestBody WifiReq req) {
        return success(roomStickerService.saveWifi(req.getSsid(), req.getSecurity(), req.getPassword(),
                Boolean.TRUE.equals(req.getHidden())));
    }

}
