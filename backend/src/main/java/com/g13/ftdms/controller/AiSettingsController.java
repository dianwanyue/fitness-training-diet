package com.g13.ftdms.controller;

import com.g13.ftdms.common.api.ApiResponse;
import com.g13.ftdms.common.exception.BizException;
import com.g13.ftdms.config.AiProperties;
import com.g13.ftdms.dto.AiDtos;
import com.g13.ftdms.security.UserPrincipal;
import com.g13.ftdms.service.ai.AiMode;
import com.g13.ftdms.service.ai.AiRuntimeConfig;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * AI 模型服务设置接口（G8/G9）。
 *
 * <p>GET 允许所有已登录用户查看当前生效模式与模型信息；PUT 仅 ADMIN 可调用
 * （在 SecurityConfig 中以 {@code PUT /api/v1/ai/settings} → hasRole("ADMIN") 限制），
 * 切换在运行态原子生效，无需重启后端。响应中不会返回 API 密钥。</p>
 */
@RestController
@RequestMapping("/api/v1/ai/settings")
public class AiSettingsController {

    private final AiProperties properties;
    private final AiRuntimeConfig runtime;

    public AiSettingsController(AiProperties properties, AiRuntimeConfig runtime) {
        this.properties = properties;
        this.runtime = runtime;
    }

    /**
     * G8 查询当前 AI 模型服务模式与可选模式信息。
     *
     * @return 当前模式与模型展示信息
     */
    @GetMapping
    public ApiResponse<AiDtos.AiSettingsResponse> get() {
        return ApiResponse.ok(view());
    }

    /**
     * G9 热切换 AI 模型服务模式。
     *
     * @param me      当前管理员
     * @param request 目标模式（local 或 api）
     * @return 切换后的设置视图
     */
    @PutMapping
    public ApiResponse<AiDtos.AiSettingsResponse> update(@AuthenticationPrincipal UserPrincipal me,
                                                         @Valid @RequestBody AiDtos.AiModeUpdateRequest request) {
        AiMode target = AiMode.parse(request.mode());
        if (target == null) {
            throw BizException.param("模式只能是 local 或 api");
        }
        runtime.switchTo(target, me.username());
        return ApiResponse.ok(view());
    }

    private AiDtos.AiSettingsResponse view() {
        AiRuntimeConfig.Snapshot snapshot = runtime.snapshot();
        AiProperties.Api api = properties.getApi();
        return new AiDtos.AiSettingsResponse(snapshot.mode().name(), runtime.apiConfigured(),
                properties.getModel(), properties.getModelName(),
                api.getModel(), api.getModelName(),
                snapshot.switchedAt(), snapshot.switchedBy());
    }
}
