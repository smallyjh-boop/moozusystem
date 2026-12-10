package cn.iocoder.yudao.module.clock.service;

import cn.iocoder.yudao.module.clock.dal.dataobject.TechnicianDO;
import cn.iocoder.yudao.module.clock.dal.dataobject.TechnicianSkillDO;
import cn.iocoder.yudao.module.clock.dal.mysql.TechnicianMapper;
import cn.iocoder.yudao.module.clock.dal.mysql.TechnicianSkillMapper;
import cn.iocoder.yudao.module.clock.framework.ClockConfigKeys;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import jakarta.annotation.Resource;
import lombok.Data;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.*;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.clock.enums.ClockErrorCodes.*;

/** 技师档案与技能（品牌级） */
@Service
public class TechnicianService {

    @Resource
    private TechnicianMapper technicianMapper;
    @Resource
    private TechnicianSkillMapper skillMapper;
    @Resource
    private ServiceItemService itemService;
    @Resource
    private AdminUserApi adminUserApi;
    @Resource
    private MoozuConfigService configService;
    @Resource
    private TransactionTemplate transactionTemplate;

    /** 技师 + 技能 */
    @Data
    public static class TechnicianView {
        private TechnicianDO technician;
        private List<Long> skillItemIds;
    }

    /** 新增或修改技师档案，并整体替换技能列表 */
    public TechnicianView save(TechnicianDO req, Collection<Long> skillItemIds) {
        // 后台用户必须属于当前租户（AdminUserApi 受租户拦截器约束）
        if (adminUserApi.getUser(req.getUserId()) == null) {
            throw exception(TECHNICIAN_USER_NOT_EXISTS);
        }
        validateLevel(req.getLevel());
        TechnicianDO sameNo = technicianMapper.selectByTechNo(req.getTechNo());
        if (sameNo != null && !sameNo.getId().equals(req.getId())) {
            throw exception(TECHNICIAN_NO_EXISTS, req.getTechNo());
        }
        TechnicianDO sameUser = technicianMapper.selectByUserId(req.getUserId());
        if (sameUser != null && !sameUser.getId().equals(req.getId())) {
            throw exception(TECHNICIAN_USER_BOUND);
        }
        Set<Long> skills = new LinkedHashSet<>(skillItemIds == null ? List.of() : skillItemIds);
        skills.forEach(itemService::validateEnabled);
        if (req.getStatus() == null) {
            req.setStatus(0);
        }
        try {
            transactionTemplate.executeWithoutResult(status -> {
                if (req.getId() == null) {
                    technicianMapper.insert(req);
                } else {
                    if (technicianMapper.selectById(req.getId()) == null) {
                        throw exception(TECHNICIAN_NOT_EXISTS);
                    }
                    technicianMapper.updateById(req);
                    skillMapper.deleteByTechnicianId(req.getId());
                }
                for (Long itemId : skills) {
                    TechnicianSkillDO skill = new TechnicianSkillDO();
                    skill.setTechnicianId(req.getId());
                    skill.setItemId(itemId);
                    skillMapper.insert(skill);
                }
            });
        } catch (DuplicateKeyException e) {
            throw exception(TECHNICIAN_NO_EXISTS, req.getTechNo());
        }
        return get(req.getId());
    }

    public TechnicianView get(Long id) {
        TechnicianDO t = technicianMapper.selectById(id);
        if (t == null) {
            return null;
        }
        TechnicianView view = new TechnicianView();
        view.setTechnician(t);
        view.setSkillItemIds(skillMapper.selectListByTechnicianId(id).stream().map(TechnicianSkillDO::getItemId).toList());
        return view;
    }

    public List<TechnicianView> list() {
        List<TechnicianDO> all = technicianMapper.selectListOrdered();
        Map<Long, List<Long>> skills = skillsByTechnician(all.stream().map(TechnicianDO::getId).toList());
        return all.stream().map(t -> {
            TechnicianView v = new TechnicianView();
            v.setTechnician(t);
            v.setSkillItemIds(skills.getOrDefault(t.getId(), List.of()));
            return v;
        }).toList();
    }

    /** 技师 → 可做的项目 */
    public Map<Long, List<Long>> skillsByTechnician(Collection<Long> technicianIds) {
        if (technicianIds.isEmpty()) {
            return Map.of();
        }
        return skillMapper.selectListByTechnicianIds(technicianIds).stream().collect(Collectors.groupingBy(
                TechnicianSkillDO::getTechnicianId, Collectors.mapping(TechnicianSkillDO::getItemId, Collectors.toList())));
    }

    public boolean hasSkill(Long technicianId, Long itemId) {
        return skillMapper.exists(technicianId, itemId);
    }

    /** 在职技师，否则抛"不存在或已停用" */
    public TechnicianDO validateActive(Long id) {
        TechnicianDO t = technicianMapper.selectById(id);
        if (t == null || t.getStatus() == null || t.getStatus() != 0) {
            throw exception(TECHNICIAN_NOT_EXISTS);
        }
        return t;
    }

    /** 当前登录用户的技师档案 */
    public TechnicianDO validateByUser(Long userId) {
        TechnicianDO t = technicianMapper.selectByUserId(userId);
        if (t == null || t.getStatus() == null || t.getStatus() != 0) {
            throw exception(NOT_TECHNICIAN);
        }
        return t;
    }

    public Map<Long, TechnicianDO> mapByIds(Collection<Long> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        return technicianMapper.selectByIds(ids).stream().collect(Collectors.toMap(TechnicianDO::getId, t -> t));
    }

    private void validateLevel(String level) {
        String levels = configService.getString(ClockConfigKeys.TECHNICIAN_LEVELS);
        boolean ok = Arrays.stream(levels.split(",")).map(String::trim).anyMatch(l -> l.equals(level));
        if (!ok) {
            throw exception(TECHNICIAN_LEVEL_INVALID, level, levels);
        }
    }

}
