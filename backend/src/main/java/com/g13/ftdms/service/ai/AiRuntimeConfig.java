package com.g13.ftdms.service.ai;

import com.g13.ftdms.common.exception.BizException;
import com.g13.ftdms.config.AiProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * AI 模型模式运行态。
 *
 * <p>保存当前生效的模型模式（本地 Ollama / 云端 API），由管理员界面通过接口
 * 原子切换，切换立即对后续报告生成生效，无需重启后端。运行态不写入数据库，
 * 后端重启后回到 {@code app.ai.mode} 配置的默认模式。</p>
 *
 * <p>防止把系统切到尚未配置密钥的 API 模式：切换前校验 {@code AI_API_KEY} 非空，
 * 未配置时拒绝切换并返回 1001，由界面提示先在服务端配置密钥。</p>
 */
@Component
public class AiRuntimeConfig {

    private static final Logger log = LoggerFactory.getLogger(AiRuntimeConfig.class);

    private final AiProperties properties;
    private final Clock clock;
    private final AtomicReference<State> state;

    public AiRuntimeConfig(AiProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;
        AiMode initial = AiMode.parse(properties.getMode());
        if (initial == null) {
            log.warn("app.ai.mode 配置值无效（{}），按 local 处理", properties.getMode());
            initial = AiMode.LOCAL;
        }
        if (initial == AiMode.API && !apiConfigured()) {
            log.warn("AI 启动于 API 模式，但未配置 AI_API_KEY；请求将按 DEGRADED 降级，直到配置密钥并重启或切换模式");
        }
        this.state = new AtomicReference<>(new State(initial, null, null));
        log.info("AI 模型服务初始模式 {}", initial);
    }

    /** 当前生效模式 */
    public AiMode mode() {
        return state.get().mode();
    }

    /** API 模式是否已配置密钥 */
    public boolean apiConfigured() {
        String key = properties.getApi() == null ? null : properties.getApi().getApiKey();
        return key != null && !key.isBlank();
    }

    /** 当前运行态快照（当前模式、最近一次热切换时间与操作人） */
    public Snapshot snapshot() {
        return Snapshot.from(state.get());
    }

    /**
     * 热切换到目标模式。
     *
     * @param target 目标模式
     * @param actor  操作人用户名（写入日志与状态）
     * @return 切换后的快照
     */
    public Snapshot switchTo(AiMode target, String actor) {
        if (target == null) {
            throw BizException.param("模式只能是 local 或 api");
        }
        if (target == AiMode.API && !apiConfigured()) {
            throw BizException.param("API 模式尚未配置模型密钥，请先在服务端设置环境变量 AI_API_KEY 后重试");
        }
        State previous = state.getAndSet(new State(target, now(), actor));
        if (previous.mode() != target) {
            log.info("AI 模型服务模式热切换 {} -> {} by {}", previous.mode(), target, actor);
        }
        return snapshot();
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
    }

    /**
     * 不可变运行态快照。
     *
     * @param mode      当前模式
     * @param switchedAt 最近一次热切换时间；从未热切换时为 null
     * @param switchedBy 最近一次热切换操作人；从未热切换时为 null
     */
    public record Snapshot(AiMode mode, LocalDateTime switchedAt, String switchedBy) {
        private static Snapshot from(State state) {
            return new Snapshot(state.mode(), state.switchedAt(), state.switchedBy());
        }
    }

    private record State(AiMode mode, LocalDateTime switchedAt, String switchedBy) {
    }
}
