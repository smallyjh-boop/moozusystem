package cn.iocoder.yudao.module.app.controller.app;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.app.service.CustomerKaraokeService;
import cn.iocoder.yudao.module.app.service.MiniTokenService;
import cn.iocoder.yudao.module.karaoke.provider.spi.PlaybackAction;
import cn.iocoder.yudao.module.karaoke.provider.spi.SearchPage;
import cn.iocoder.yudao.module.karaoke.service.KaraokeBindingService;
import cn.iocoder.yudao.module.karaoke.service.KaraokeQueueService;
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

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

/**
 * 顾客 - 点歌（/app-api/karaoke/*，tenant-id 头 + room-token 头）。会话编号取自令牌，只能操作本包房当前会话。
 */
@Tag(name = "顾客 - 点歌")
@RestController
@RequestMapping("/karaoke")
@Validated
@PermitAll
public class CustomerKaraokeController {

    @Resource
    private CustomerKaraokeService customerKaraokeService;
    @Resource
    private MiniTokenService miniTokenService;

    @Data
    public static class AddReq {
        @NotBlank @Size(max = 64) private String songId;
        @NotBlank @Size(max = 40) private String idempotencyKey;
    }

    @Data
    public static class EntryReq {
        @NotBlank @Size(max = 32) private String entryId;
        @NotBlank @Size(max = 40) private String idempotencyKey;
    }

    @Data
    public static class ControlReq {
        @NotNull private PlaybackAction action;
        @NotBlank @Size(max = 40) private String idempotencyKey;
    }

    private MiniTokenService.RoomPrincipal room(String token) {
        return miniTokenService.requireRoom(token);
    }

    @GetMapping("/capabilities")
    @Operation(summary = "本包房点歌能力（前端据此显示按钮）")
    public CommonResult<KaraokeBindingService.RoomCapabilities> capabilities(
            @RequestHeader(value = MiniTokenService.HEADER_ROOM, required = false) String roomToken) {
        return success(customerKaraokeService.capabilities(room(roomToken)));
    }

    @GetMapping("/control-permission")
    @Operation(summary = "当前顾客能否切歌 / 删歌 / 置顶 / 控制播放（门店配置 karaoke.guest.controlPermission）")
    public CommonResult<Boolean> controlPermission(
            @RequestHeader(value = MiniTokenService.HEADER_ROOM, required = false) String roomToken) {
        MiniTokenService.RoomPrincipal p = room(roomToken);
        return success(p.inStore(() -> customerKaraokeService.canControl(p)));
    }

    @GetMapping("/song/search")
    @Operation(summary = "搜歌（歌名 / 歌手 / 拼音首字母）")
    public CommonResult<SearchPage> search(
            @RequestHeader(value = MiniTokenService.HEADER_ROOM, required = false) String roomToken,
            @RequestParam(value = "keyword", required = false) @Size(max = 64) String keyword,
            @RequestParam(value = "language", required = false) @Size(max = 16) String language,
            @RequestParam(value = "pageNo", defaultValue = "1") int pageNo,
            @RequestParam(value = "pageSize", defaultValue = "20") int pageSize) {
        return success(customerKaraokeService.search(room(roomToken), keyword, language, pageNo, pageSize));
    }

    @GetMapping("/queue/get")
    @Operation(summary = "已点队列")
    public CommonResult<KaraokeQueueService.QueueView> queue(
            @RequestHeader(value = MiniTokenService.HEADER_ROOM, required = false) String roomToken,
            @RequestParam(value = "sinceVersion", required = false) Long sinceVersion,
            @RequestParam(value = "sinceSeq", required = false) Long sinceSeq) {
        return success(customerKaraokeService.queue(room(roomToken), sinceVersion, sinceSeq));
    }

    @PostMapping("/queue/add")
    @Operation(summary = "点歌")
    public CommonResult<KaraokeQueueService.OpResult> add(
            @RequestHeader(value = MiniTokenService.HEADER_ROOM, required = false) String roomToken,
            @Valid @RequestBody AddReq req) {
        return success(customerKaraokeService.add(room(roomToken), req.getSongId(), req.getIdempotencyKey()));
    }

    @PostMapping("/queue/top")
    @Operation(summary = "置顶")
    public CommonResult<KaraokeQueueService.OpResult> top(
            @RequestHeader(value = MiniTokenService.HEADER_ROOM, required = false) String roomToken,
            @Valid @RequestBody EntryReq req) {
        return success(customerKaraokeService.top(room(roomToken), req.getEntryId(), req.getIdempotencyKey()));
    }

    @PostMapping("/queue/remove")
    @Operation(summary = "删除已点歌曲")
    public CommonResult<KaraokeQueueService.OpResult> remove(
            @RequestHeader(value = MiniTokenService.HEADER_ROOM, required = false) String roomToken,
            @Valid @RequestBody EntryReq req) {
        return success(customerKaraokeService.remove(room(roomToken), req.getEntryId(), req.getIdempotencyKey()));
    }

    @PostMapping("/queue/control")
    @Operation(summary = "播放控制：PLAY / PAUSE / NEXT 切歌 / REPLAY / VOCAL_ORIGINAL / VOCAL_ACCOMPANIMENT / PITCH_UP / PITCH_DOWN")
    public CommonResult<KaraokeQueueService.OpResult> control(
            @RequestHeader(value = MiniTokenService.HEADER_ROOM, required = false) String roomToken,
            @Valid @RequestBody ControlReq req) {
        return success(customerKaraokeService.control(room(roomToken), req.getAction(), req.getIdempotencyKey()));
    }

}
