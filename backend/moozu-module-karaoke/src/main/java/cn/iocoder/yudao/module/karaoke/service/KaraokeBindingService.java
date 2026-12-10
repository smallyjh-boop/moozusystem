package cn.iocoder.yudao.module.karaoke.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.module.karaoke.dal.dataobject.KaraokeRoomBindingDO;
import cn.iocoder.yudao.module.karaoke.dal.mysql.KaraokeRoomBindingMapper;
import cn.iocoder.yudao.module.karaoke.provider.KaraokeProviderRegistry;
import cn.iocoder.yudao.module.karaoke.provider.redirect.RedirectProvider;
import cn.iocoder.yudao.module.karaoke.provider.spi.Capability;
import cn.iocoder.yudao.module.karaoke.provider.spi.KaraokeProvider;
import cn.iocoder.yudao.module.karaoke.provider.spi.ProviderContext;
import cn.iocoder.yudao.module.karaoke.provider.spi.ProviderMode;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomDO;
import cn.iocoder.yudao.module.store.dal.mysql.RoomMapper;
import jakarta.annotation.Resource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;

import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.karaoke.enums.KaraokeErrorCodes.*;

/**
 * 包房点歌源绑定（门店级配置）：每个包房选 A / B / C 方式和点歌源，同一家店可以混用。
 */
@Service
public class KaraokeBindingService {

    @Resource
    private KaraokeRoomBindingMapper bindingMapper;
    @Resource
    private RoomMapper roomMapper;
    @Resource
    private KaraokeProviderRegistry registry;

    /** 包房绑定 + 适配器（服务内部用） */
    public record Bound(KaraokeRoomBindingDO binding, ProviderMode mode, KaraokeProvider provider,
                        Map<String, String> config) {

        public ProviderContext context(Long sessionId) {
            return new ProviderContext(StoreContextHolder.getRequiredStoreId(), binding.getRoomId(), sessionId, mode, config);
        }
    }

    /** 包房能力（给前端决定显示哪些按钮） */
    public record RoomCapabilities(Long roomId, String mode, String providerCode, String providerName,
                                   List<String> capabilities) {
    }

    public record BindingView(Long roomId, String mode, String providerCode, Map<String, String> config) {
    }

    public record ProviderView(String code, String name, List<String> modes, List<String> capabilities,
                               boolean implemented) {
    }

    /** 绑定（或改绑）包房点歌源 */
    public BindingView bind(Long roomId, ProviderMode mode, String providerCode, Map<String, String> config) {
        RoomDO room = roomMapper.selectById(roomId);
        if (room == null) {
            throw exception(ROOM_NOT_EXISTS);
        }
        KaraokeProvider provider = registry.get(providerCode);
        if (!provider.modes().contains(mode)) {
            throw exception(PROVIDER_MODE_INVALID, providerCode, mode);
        }
        if (provider.capabilities().isEmpty()) {
            throw exception(PROVIDER_NOT_IMPLEMENTED, providerCode);
        }
        Map<String, String> cfg = config == null ? Map.of() : config;
        if (mode == ProviderMode.C_REDIRECT) {
            RedirectProvider.validateConfig(cfg);
        }
        String json = cfg.isEmpty() ? null : JsonUtils.toJsonString(new TreeMap<>(cfg));
        if (json != null && json.length() > 2000) {
            throw exception(PROVIDER_CONFIG_INVALID, "配置过长");
        }
        KaraokeRoomBindingDO existing = bindingMapper.selectByRoom(roomId);
        if (existing == null) {
            KaraokeRoomBindingDO b = new KaraokeRoomBindingDO();
            b.setRoomId(roomId);
            b.setMode(mode.name());
            b.setProviderCode(providerCode);
            b.setProviderConfig(json);
            try {
                bindingMapper.insert(b);
                return new BindingView(roomId, mode.name(), providerCode, cfg);
            } catch (DuplicateKeyException e) {
                existing = bindingMapper.selectByRoom(roomId);
            }
        }
        existing.setMode(mode.name());
        existing.setProviderCode(providerCode);
        existing.setProviderConfig(json);
        bindingMapper.updateById(existing);
        return new BindingView(roomId, mode.name(), providerCode, cfg);
    }

    public Bound require(Long roomId) {
        KaraokeRoomBindingDO b = bindingMapper.selectByRoom(roomId);
        if (b == null) {
            throw exception(ROOM_NOT_BOUND);
        }
        return new Bound(b, ProviderMode.valueOf(b.getMode()), registry.get(b.getProviderCode()), parseConfig(b));
    }

    public RoomCapabilities capabilities(Long roomId) {
        Bound bound = require(roomId);
        List<String> caps = bound.provider().capabilities().stream().sorted().map(Capability::name).toList();
        return new RoomCapabilities(roomId, bound.mode().name(), bound.provider().code(),
                bound.provider().displayName(), caps);
    }

    public List<BindingView> list() {
        return bindingMapper.selectList().stream()
                .map(b -> new BindingView(b.getRoomId(), b.getMode(), b.getProviderCode(), parseConfig(b)))
                .toList();
    }

    public List<ProviderView> providers() {
        return registry.all().stream().map(p -> new ProviderView(p.code(), p.displayName(),
                p.modes().stream().sorted().map(Enum::name).toList(),
                p.capabilities().stream().sorted().map(Enum::name).toList(),
                !p.capabilities().isEmpty())).toList();
    }

    private static Map<String, String> parseConfig(KaraokeRoomBindingDO b) {
        if (StrUtil.isBlank(b.getProviderConfig())) {
            return Map.of();
        }
        return Collections.unmodifiableMap(JsonUtils.parseObject(b.getProviderConfig(), new TypeReference<Map<String, String>>() {
        }));
    }

}
