package com.g13.ftdms.service;

import com.g13.ftdms.common.api.ErrorCode;
import com.g13.ftdms.common.exception.BizException;
import com.g13.ftdms.dto.FitnessGoalDtos;
import com.g13.ftdms.dto.PlanDtos;
import com.g13.ftdms.entity.Exercise;
import com.g13.ftdms.entity.PlanItem;
import com.g13.ftdms.entity.TrainingPlan;
import com.g13.ftdms.entity.UserFitnessProfile;
import com.g13.ftdms.repository.ExerciseRepository;
import com.g13.ftdms.repository.PlanItemRepository;
import com.g13.ftdms.repository.TrainingPlanRepository;
import com.g13.ftdms.repository.UserFitnessProfileRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 健身目标与预设计划服务（接口族 A7 / A8）。
 *
 * <p>新用户注册后选择健身目标，服务端把对应入门预设落成 3 条待执行训练计划
 * （明天、第 4 天、第 6 天，见 {@link FitnessGoalPresets} 的 dayOffset）。
 * 同一目标重复提交保持幂等；更换目标只新增尚未存在的预设计划，不删除历史计划。
 * 计划标题在预设中固定，便于识别与避免重复创建。</p>
 */
@Service
public class FitnessGoalService {

    private static final Logger log = LoggerFactory.getLogger(FitnessGoalService.class);

    private final UserFitnessProfileRepository profileRepository;
    private final TrainingPlanRepository planRepository;
    private final PlanItemRepository planItemRepository;
    private final ExerciseRepository exerciseRepository;
    private final Clock clock;

    public FitnessGoalService(UserFitnessProfileRepository profileRepository,
                              TrainingPlanRepository planRepository,
                              PlanItemRepository planItemRepository,
                              ExerciseRepository exerciseRepository,
                              Clock clock) {
        this.profileRepository = profileRepository;
        this.planRepository = planRepository;
        this.planItemRepository = planItemRepository;
        this.exerciseRepository = exerciseRepository;
        this.clock = clock;
    }

    /** 三种可选健身目标与对应入门预设计划 */
    @Transactional(readOnly = true)
    public List<FitnessGoalDtos.GoalPresetView> presets() {
        return FitnessGoalPresets.all();
    }

    /** 当前用户已绑定的目标（未选择时为 null） */
    @Transactional(readOnly = true)
    public UserFitnessProfile currentProfile(Long userId) {
        return profileRepository.findById(userId).orElse(null);
    }

    /** 当前目标的展示标签（未选择时返回 null） */
    @Transactional(readOnly = true)
    public String goalLabel(Long userId) {
        UserFitnessProfile profile = currentProfile(userId);
        if (profile == null) {
            return null;
        }
        FitnessGoalDtos.GoalPresetView preset = FitnessGoalPresets.find(profile.getGoal());
        return preset == null ? profile.getGoal() : preset.label();
    }

    /** 当前绑定的预设计划标题（未选择时返回 null） */
    @Transactional(readOnly = true)
    public String presetPlanTitle(Long userId) {
        UserFitnessProfile profile = currentProfile(userId);
        if (profile == null) {
            return null;
        }
        FitnessGoalDtos.GoalPresetView preset = FitnessGoalPresets.find(profile.getGoal());
        return preset == null ? null : preset.planTitle();
    }

    /**
     * 选择或更换健身目标，并绑定对应的入门预设计划。
     *
     * @param userId 当前用户
     * @param goal   目标代码
     * @return 绑定结果（含本次新建的计划列表；幂等重复提交时为空列表）
     * @throws BizException 1001 目标取值非法
     */
    @Transactional
    public FitnessGoalDtos.GoalBindingResponse selectGoal(Long userId, String goal) {
        FitnessGoalDtos.GoalPresetView preset = FitnessGoalPresets.find(goal);
        if (preset == null) {
            throw BizException.param("健身目标只能是 MUSCLE_GAIN、FAT_LOSS 或 GENERAL_FITNESS");
        }
        LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        UserFitnessProfile profile = profileRepository.findById(userId).orElse(null);
        boolean sameGoal = profile != null && goal.equals(profile.getGoal());
        if (profile == null) {
            profile = new UserFitnessProfile();
            profile.setUserId(userId);
            profile.setGoal(goal);
            profile.setPresetKey(preset.goal());
            profile.setBoundAt(now);
            profileRepository.save(profile);
        } else if (!sameGoal) {
            profile.setGoal(goal);
            profile.setPresetKey(preset.goal());
            profileRepository.save(profile);
        }

        List<PlanDtos.PlanCreateResponse> created = sameGoal ? List.of() : bindPreset(userId, preset, now.toLocalDate());
        log.info("健身目标绑定 userId={} goal={} preset={} createdPlans={} repeat={}",
                userId, goal, preset.goal(), created.size(), sameGoal);
        return new FitnessGoalDtos.GoalBindingResponse(goal, preset.label(), preset.goal(),
                preset.planTitle(), preset.planSummary(), profile.getBoundAt(), created);
    }

    /** 按预设计划落库；名称解析不到的动作会被跳过，已有同名同日开始日期的计划不重复创建 */
    private List<PlanDtos.PlanCreateResponse> bindPreset(Long userId, FitnessGoalDtos.GoalPresetView preset,
                                                        LocalDate today) {
        Map<String, Long> exercises = activeExerciseIdsByName();
        // 已存在的计划标题（今天至未来 6 天），用于幂等判断
        Map<String, Boolean> existing = new HashMap<>();
        for (TrainingPlan plan : planRepository.findByUserIdAndPlannedDateBetweenOrderByPlannedDateDescIdDesc(
                userId, today, today.plusDays(6))) {
            existing.put(plan.getPlannedDate() + "|" + normalize(plan.getTitle()), Boolean.TRUE);
        }

        List<PlanDtos.PlanCreateResponse> created = new ArrayList<>();
        for (FitnessGoalDtos.PresetSessionView session : preset.sessions()) {
            LocalDate date = today.plusDays(session.dayOffset());
            String key = date + "|" + normalize(session.title());
            if (existing.containsKey(key)) {
                continue;
            }
            List<PlanItem> items = new ArrayList<>();
            List<PlanDtos.PlanItemRequest> requestItems = new ArrayList<>();
            for (FitnessGoalDtos.PresetItemView item : session.items()) {
                Long exerciseId = exercises.get(item.exerciseName());
                if (exerciseId == null) {
                    continue;
                }
                PlanItem entity = new PlanItem();
                entity.setExerciseId(exerciseId);
                entity.setTargetSets(item.sets());
                entity.setTargetReps(item.reps());
                entity.setOrderNo(requestItems.size());
                items.add(entity);
                requestItems.add(new PlanDtos.PlanItemRequest(exerciseId, item.sets(), item.reps(), null,
                        requestItems.size()));
            }
            if (items.isEmpty()) {
                log.warn("预设动作未能匹配动作库，跳过该次训练 userId={} session={}", userId, session.title());
                continue;
            }

            TrainingPlan plan = new TrainingPlan();
            plan.setUserId(userId);
            plan.setPlannedDate(date);
            plan.setTitle(session.title());
            plan.setNote(buildNote(preset, session));
            plan.setStatus("PLANNED");
            TrainingPlan saved = planRepository.save(plan);

            items.forEach(item -> item.setPlanId(saved.getId()));
            planItemRepository.saveAll(items);
            existing.put(key, Boolean.TRUE);
            created.add(new PlanDtos.PlanCreateResponse(saved.getId(), saved.getPlannedDate(),
                    saved.getTitle(), saved.getStatus()));
        }
        return created;
    }

    private String buildNote(FitnessGoalDtos.GoalPresetView preset, FitnessGoalDtos.PresetSessionView session) {
        String note = session.note() + " 计划：" + preset.planTitle() + "。";
        return note.length() > 500 ? note.substring(0, 500) : note;
    }

    private Map<String, Long> activeExerciseIdsByName() {
        Map<String, Long> map = new HashMap<>();
        for (Exercise exercise : exerciseRepository.findAll()) {
            if ("ACTIVE".equals(exercise.getStatus()) && exercise.getIsPublic() != null
                    && exercise.getIsPublic() == 1) {
                map.putIfAbsent(exercise.getName(), exercise.getId());
            }
        }
        return map;
    }

    private String normalize(String s) {
        return s == null ? "" : s.trim();
    }
}
