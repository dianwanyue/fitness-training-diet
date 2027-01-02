package com.g13.ftdms.controller;

import com.g13.ftdms.common.api.ApiResponse;
import com.g13.ftdms.dto.FitnessGoalDtos;
import com.g13.ftdms.security.UserPrincipal;
import com.g13.ftdms.service.FitnessGoalService;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 健身目标与预设计划接口（接口族 A7 / A8）。
 *
 * <p>A7 获取三种可选目标及入门预设计划（登录后可读）；
 * A8 选择/更换当前目标并绑定预设计划（仅影响本人）。</p>
 */
@RestController
@RequestMapping("/api/v1")
public class FitnessGoalController {

    private final FitnessGoalService fitnessGoalService;

    public FitnessGoalController(FitnessGoalService fitnessGoalService) {
        this.fitnessGoalService = fitnessGoalService;
    }

    /** A7 查询可选健身目标与预设计划 */
    @GetMapping("/fitness-goals/presets")
    public ApiResponse<List<FitnessGoalDtos.GoalPresetView>> presets() {
        return ApiResponse.ok(fitnessGoalService.presets());
    }

    /** A8 选择或更换当前健身目标，并绑定对应预设计划 */
    @PutMapping("/users/me/fitness-goal")
    public ApiResponse<FitnessGoalDtos.GoalBindingResponse> selectGoal(
            @AuthenticationPrincipal UserPrincipal me,
            @Valid @RequestBody FitnessGoalDtos.SelectGoalRequest request) {
        return ApiResponse.ok(fitnessGoalService.selectGoal(me.id(), request.goal()));
    }
}
