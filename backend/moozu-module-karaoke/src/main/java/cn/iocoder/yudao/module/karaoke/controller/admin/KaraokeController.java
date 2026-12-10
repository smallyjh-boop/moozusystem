package cn.iocoder.yudao.module.karaoke.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.store.core.aop.StoreRequired;
import cn.iocoder.yudao.module.karaoke.dal.dataobject.KaraokePlayRecordDO;
import cn.iocoder.yudao.module.karaoke.dal.mysql.KaraokePlayRecordMapper;
import cn.iocoder.yudao.module.karaoke.provider.spi.*;
import cn.iocoder.yudao.module.karaoke.service.KaraokeBindingService;
import cn.iocoder.yudao.module.karaoke.service.KaraokeDeviceService;
import cn.iocoder.yudao.module.karaoke.service.KaraokeQueueService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

/**
 * 点歌接口（门店级，需 store-id 请求头）：点歌源配置、播放盒登记、搜索、已点队列、播放控制、点歌记录。
 * 写操作必须带 idempotencyKey（客户端生成，重试时复用）。
 *
 * 顾客扫码点歌本期先用员工接口（TODO：扫码会话级令牌——包房码换取只对该会话有效、随结账失效的顾客令牌，
 * 只开放搜索 / 加歌 / 置顶 / 删除自己点的 / 查看队列）。
 */
@Tag(name = "管理后台 - 点歌（统一点歌层）")
@RestController
@RequestMapping("/karaoke")
@Validated
@StoreRequired
public class KaraokeController {

    @Resource
    private KaraokeBindingService bindingService;
    @Resource
    private KaraokeQueueService queueService;
    @Resource
    private KaraokeDeviceService deviceService;
    @Resource
    private KaraokePlayRecordMapper recordMapper;

    @Data
    public static class BindReq {
        @NotNull private Long roomId;
        @NotNull private ProviderMode mode;
        @NotBlank @Size(max = 32) private String providerCode;
        /** 点歌源配置（字符串键值），如跳转模式的 url 模板；不得放密钥 */
        private Map<String, String> config;
    }

    @Data
    public static class AddReq {
        @NotNull private Long sessionId;
        @NotBlank @Size(max = 64) private String songId;
        /** 会员（可空；为空时从开台会话读取） */
        private Long memberId;
        @NotBlank @Size(max = 64) private String idempotencyKey;
    }

    @Data
    public static class EntryReq {
        @NotNull private Long sessionId;
        @NotBlank @Size(max = 32) private String entryId;
        @NotBlank @Size(max = 64) private String idempotencyKey;
    }

    @Data
    public static class ControlReq {
        @NotNull private Long sessionId;
        @NotNull private PlaybackAction action;
        @NotBlank @Size(max = 64) private String idempotencyKey;
    }

    @Data
    public static class DeviceReq {
        @NotNull private Long roomId;
        @NotBlank @Size(max = 64) @Pattern(regexp = "[A-Za-z0-9_-]+") private String deviceCode;
    }

    // ========== 点歌源配置 ==========

    @GetMapping("/provider/list")
    @Operation(summary = "已接入的点歌源（适配器）及能力")
    @PreAuthorize("@ss.hasPermission('karaoke:binding:query')")
    public CommonResult<List<KaraokeBindingService.ProviderView>> providers() {
        return success(bindingService.providers());
    }

    @PostMapping("/room/bind")
    @Operation(summary = "配置包房点歌方式（A/B/C）与点歌源；同一家店可混用")
    @PreAuthorize("@ss.hasPermission('karaoke:binding:update')")
    public CommonResult<KaraokeBindingService.BindingView> bind(@Valid @RequestBody BindReq req) {
        return success(bindingService.bind(req.getRoomId(), req.getMode(), req.getProviderCode(), req.getConfig()));
    }

    @GetMapping("/room/binding/list")
    @Operation(summary = "本店包房点歌源绑定")
    @PreAuthorize("@ss.hasPermission('karaoke:binding:query')")
    public CommonResult<List<KaraokeBindingService.BindingView>> bindings() {
        return success(bindingService.list());
    }

    @GetMapping("/room/capabilities")
    @Operation(summary = "查询包房点歌能力（前端据此决定显示哪些按钮）")
    @PreAuthorize("@ss.hasPermission('karaoke:queue:query')")
    public CommonResult<KaraokeBindingService.RoomCapabilities> capabilities(@RequestParam("roomId") Long roomId) {
        return success(bindingService.capabilities(roomId));
    }

    // ========== 播放盒登记 ==========

    @PostMapping("/device/register")
    @Operation(summary = "登记播放盒（返回设备密钥和登记二维码内容 bindUri，只返回这一次）")
    @PreAuthorize("@ss.hasPermission('karaoke:device:manage')")
    public CommonResult<KaraokeDeviceService.DeviceSecret> registerDevice(@Valid @RequestBody DeviceReq req) {
        return success(deviceService.register(req.getRoomId(), req.getDeviceCode(), requestBaseUrl()));
    }

    @GetMapping("/device/list")
    @Operation(summary = "本店播放盒（不含密钥）")
    @PreAuthorize("@ss.hasAnyPermissions('karaoke:device:query', 'karaoke:device:manage')")
    public CommonResult<List<KaraokeDeviceService.DeviceView>> listDevices() {
        return success(deviceService.list());
    }

    @PostMapping("/device/rotate-key")
    @Operation(summary = "轮换播放盒密钥（旧密钥立即失效；停用的设备轮换后重新启用；返回新的登记二维码内容）")
    @PreAuthorize("@ss.hasPermission('karaoke:device:manage')")
    public CommonResult<KaraokeDeviceService.DeviceSecret> rotateKey(@RequestParam("deviceCode") String deviceCode) {
        return success(deviceService.rotateKey(deviceCode, requestBaseUrl()));
    }

    @PostMapping("/device/disable")
    @Operation(summary = "停用播放盒（签名一律拒绝）")
    @PreAuthorize("@ss.hasPermission('karaoke:device:manage')")
    public CommonResult<Boolean> disableDevice(@RequestParam("deviceCode") String deviceCode) {
        deviceService.disable(deviceCode);
        return success(true);
    }

    /** 本次请求的云端地址（未配置 moozu.karaoke.device-base-url 时写进登记二维码） */
    private static String requestBaseUrl() {
        try {
            return ServletUriComponentsBuilder.fromCurrentContextPath().build().toUriString();
        } catch (IllegalStateException e) {
            return null;
        }
    }

    // ========== 搜索 ==========

    @GetMapping("/song/search")
    @Operation(summary = "搜索歌曲（歌名 / 歌手 / 拼音首字母），按会话或包房所绑定的点歌源")
    @PreAuthorize("@ss.hasPermission('karaoke:queue:query')")
    public CommonResult<SearchPage> search(@RequestParam(value = "sessionId", required = false) Long sessionId,
                                           @RequestParam(value = "roomId", required = false) Long roomId,
                                           @RequestParam(value = "keyword", required = false) String keyword,
                                           @RequestParam(value = "language", required = false) String language,
                                           @RequestParam(value = "pageNo", defaultValue = "1") int pageNo,
                                           @RequestParam(value = "pageSize", defaultValue = "20") int pageSize) {
        return success(queueService.search(sessionId, roomId, new SearchQuery(keyword, language, pageNo, pageSize)));
    }

    @GetMapping("/song/get")
    @Operation(summary = "歌曲详情")
    @PreAuthorize("@ss.hasPermission('karaoke:queue:query')")
    public CommonResult<SongInfo> song(@RequestParam(value = "sessionId", required = false) Long sessionId,
                                       @RequestParam(value = "roomId", required = false) Long roomId,
                                       @RequestParam("songId") String songId) {
        return success(queueService.songDetail(sessionId, roomId, songId));
    }

    @GetMapping("/redirect")
    @Operation(summary = "C 模式：跳转原厂点歌的链接 / 二维码内容")
    @PreAuthorize("@ss.hasPermission('karaoke:queue:query')")
    public CommonResult<RedirectInfo> redirect(@RequestParam("sessionId") Long sessionId) {
        return success(queueService.redirect(sessionId));
    }

    // ========== 已点队列 ==========

    @PostMapping("/queue/add")
    @Operation(summary = "点歌（加入已点队列）")
    @PreAuthorize("@ss.hasPermission('karaoke:queue:operate')")
    public CommonResult<KaraokeQueueService.OpResult> add(@Valid @RequestBody AddReq req) {
        return success(queueService.add(req.getSessionId(), req.getSongId(), req.getMemberId(), req.getIdempotencyKey()));
    }

    @PostMapping("/queue/top")
    @Operation(summary = "置顶")
    @PreAuthorize("@ss.hasPermission('karaoke:queue:operate')")
    public CommonResult<KaraokeQueueService.OpResult> top(@Valid @RequestBody EntryReq req) {
        return success(queueService.top(req.getSessionId(), req.getEntryId(), req.getIdempotencyKey()));
    }

    @PostMapping("/queue/remove")
    @Operation(summary = "删除已点歌曲")
    @PreAuthorize("@ss.hasPermission('karaoke:queue:operate')")
    public CommonResult<KaraokeQueueService.OpResult> remove(@Valid @RequestBody EntryReq req) {
        return success(queueService.remove(req.getSessionId(), req.getEntryId(), req.getIdempotencyKey()));
    }

    @PostMapping("/queue/control")
    @Operation(summary = "播放控制：PLAY / PAUSE / NEXT 切歌 / REPLAY 重唱 / VOCAL_ORIGINAL / VOCAL_ACCOMPANIMENT / PITCH_UP / PITCH_DOWN")
    @PreAuthorize("@ss.hasPermission('karaoke:queue:operate')")
    public CommonResult<KaraokeQueueService.OpResult> control(@Valid @RequestBody ControlReq req) {
        return success(queueService.control(req.getSessionId(), req.getAction(), req.getIdempotencyKey()));
    }

    @GetMapping("/queue/get")
    @Operation(summary = "查看已点队列（带 seq / version；sinceVersion 未变化时只回 unchanged，sinceSeq 之后的指令放 changes）")
    @PreAuthorize("@ss.hasPermission('karaoke:queue:query')")
    public CommonResult<KaraokeQueueService.QueueView> queue(@RequestParam("sessionId") Long sessionId,
                                                             @RequestParam(value = "sinceVersion", required = false) Long sinceVersion,
                                                             @RequestParam(value = "sinceSeq", required = false) Long sinceSeq) {
        return success(queueService.get(sessionId, sinceVersion, sinceSeq));
    }

    // ========== 点歌记录 ==========

    @GetMapping("/play-record/list")
    @Operation(summary = "点歌记录（按营业日，可按会话过滤；一次最多 1000 条）")
    @PreAuthorize("@ss.hasPermission('karaoke:record:query')")
    public CommonResult<List<KaraokePlayRecordDO>> records(
            @RequestParam("businessDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate businessDate,
            @RequestParam(value = "sessionId", required = false) Long sessionId) {
        return success(recordMapper.selectListByDate(businessDate, sessionId));
    }

}
