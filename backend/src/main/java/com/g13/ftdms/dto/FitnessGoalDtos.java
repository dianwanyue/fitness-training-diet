package com.g13.ftdms.dto;

import com.g13.ftdms.common.validation.ValidationPatterns;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 健身目标与预设计划相关载体（接口族 A7 / A8）。
 */
public final class FitnessGoalDtos {

    private FitnessGoalDtos() {
    }

    /** 选择或更换健身目标请求 */
    public record SelectGoalRequest(
            @NotBlank(message = "健身目标不能为空")
            @Pattern(regexp = "^(MUSCLE_GAIN|FAT_LOSS|GENERAL_FITNESS)$",
                    message = "健身目标只能是 MUSCLE_GAIN、FAT_LOSS 或 GENERAL_FITNESS")
            String goal
    ) {
    }

    /** 预设训练计划中的单个动作 */
    public record PresetItemView(String exerciseName, int sets, int reps, String note) {
    }

    /** 预设训练计划中的一次训练课 */
    public record PresetSessionView(int dayOffset, String title, String note, List<PresetItemView> items) {
    }

    /** 三种可选健身目标及对应入门预设计划 */
    public record GoalPresetView(
            String goal,
            String label,
            String description,
            String planTitle,
            String planSummary,
            String frequency,
            String guidance,
            List<PresetSessionView> sessions
    ) {
    }

    /** 绑定结果：当前目标与已落成的训练计划 */
    public record GoalBindingResponse(
            String goal,
            String label,
            String presetKey,
            String planTitle,
            String planSummary,
            LocalDateTime boundAt,
            List<PlanDtos.PlanCreateResponse> createdPlans
    ) {
    }
}
