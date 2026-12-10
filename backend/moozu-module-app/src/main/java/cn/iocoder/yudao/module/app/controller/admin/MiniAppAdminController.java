package cn.iocoder.yudao.module.app.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.store.core.aop.StoreRequired;
import cn.iocoder.yudao.module.app.dal.dataobject.MiniMessageDO;
import cn.iocoder.yudao.module.app.service.MiniAdminService;
import cn.iocoder.yudao.module.app.service.MiniSceneService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

/**
 * 管理后台 - 小程序（门店级，需 store-id）：包房码生成 / 吊销、加钟确认码（技师端调用）、推送账单待付、订阅消息记录、小程序支付单。
 */
@Tag(name = "管理后台 - 小程序码、订阅消息、小程序支付单")
@RestController
@RequestMapping("/app")
@Validated
@StoreRequired
public class MiniAppAdminController {

    @Resource
    private MiniSceneService miniSceneService;
    @Resource
    private MiniAdminService miniAdminService;

    @Data
    public static class RoomSceneReq {
        @NotNull private Long roomId;
        @Max(3650) private Integer ttlDays;
        @Size(max = 200) private String remark;
    }

    @Data
    public static class ExtSceneReq {
        /** 发起加钟时返回的一次性令牌 */
        @NotBlank @Size(max = 128) private String extToken;
    }

    @PostMapping("/scene/room")
    @Operation(summary = "生成包房码（scene ≤32 字符 + 小程序码图片 + H5 链接）；打印成桌贴")
    @PreAuthorize("@ss.hasPermission('app:scene:manage')")
    public CommonResult<MiniSceneService.SceneView> roomScene(@Valid @RequestBody RoomSceneReq req) {
        return success(miniSceneService.createRoomScene(req.getRoomId(), req.getTtlDays(), req.getRemark()));
    }

    @PostMapping("/scene/room/rotate")
    @Operation(summary = "包房换码：吊销本包房所有旧包房码、已扫旧码的顾客令牌立即失效，并生成新码（桌贴外泄时用）")
    @PreAuthorize("@ss.hasPermission('app:scene:manage')")
    public CommonResult<MiniSceneService.SceneView> rotateRoomScene(@Valid @RequestBody RoomSceneReq req) {
        return success(miniSceneService.rotateRoomScene(req.getRoomId(), req.getTtlDays(), req.getRemark()));
    }

    @PostMapping("/scene/clock-extension")
    @Operation(summary = "加钟确认码：技师 / 服务员发起加钟后，用拿到的一次性令牌换小程序码（同时给本包房顾客发订阅消息）")
    @PreAuthorize("@ss.hasAnyPermissions('clock:tech:self', 'clock:extension:request')")
    public CommonResult<MiniSceneService.SceneView> extScene(@Valid @RequestBody ExtSceneReq req) {
        return success(miniSceneService.createClockExtensionScene(req.getExtToken()));
    }

    @GetMapping("/scene/list")
    @Operation(summary = "本店小程序码（ROOM / CLOCK_EXT，最近 500 条）")
    @PreAuthorize("@ss.hasPermission('app:scene:query')")
    public CommonResult<List<MiniSceneService.SceneView>> list(
            @RequestParam(value = "sceneType", required = false) String sceneType,
            @RequestParam(value = "roomId", required = false) Long roomId) {
        return success(miniSceneService.list(sceneType, roomId));
    }

    @PostMapping("/scene/revoke")
    @Operation(summary = "吊销小程序码（桌贴丢失 / 重新打印）")
    @PreAuthorize("@ss.hasPermission('app:scene:manage')")
    public CommonResult<Boolean> revoke(@RequestParam("id") Long id) {
        miniSceneService.revoke(id);
        return success(true);
    }

    @PostMapping("/notify/bill-due")
    @Operation(summary = "推送账单待付订阅消息（开始结账后，给本包房扫过码、授权过的顾客）")
    @PreAuthorize("@ss.hasPermission('app:notify:send')")
    public CommonResult<List<MiniMessageDO>> billDue(@RequestParam("sessionId") Long sessionId) {
        return success(miniAdminService.notifyBillDue(sessionId));
    }

    @GetMapping("/message/list")
    @Operation(summary = "订阅消息发送记录（最近 200 条；模拟通道也在这里看内容）")
    @PreAuthorize("@ss.hasPermission('app:notify:query')")
    public CommonResult<List<MiniMessageDO>> messages(@RequestParam(value = "openId", required = false) String openId,
                                                      @RequestParam(value = "templateKey", required = false) String templateKey) {
        return success(miniAdminService.messages(openId, templateKey));
    }


}
