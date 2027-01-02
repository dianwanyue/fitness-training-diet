package com.g13.ftdms.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * AI 分析模块配置（前缀 {@code app.ai}）。
 *
 * <p>支持两种可热切换的模型服务：</p>
 * <ul>
 *   <li>{@code local}：服务端本地部署的 Ollama（默认，数据不出服务器）；</li>
 *   <li>{@code api}：OpenAI 兼容的云端 API（默认对接阿里云百炼 DashScope），
 *       运行时可由管理员通过界面热切换，无需重启后端。</li>
 * </ul>
 *
 * <p>所有参数均可由环境变量覆盖：</p>
 * <ul>
 *   <li>{@code AI_MODE} / {@code app.ai.mode}：启动时的默认模式，{@code local} 或 {@code api}；</li>
 *   <li>{@code OLLAMA_BASE_URL}、{@code OLLAMA_MODEL}、{@code OLLAMA_MODEL_NAME}：本地 Ollama 配置；</li>
 *   <li>{@code AI_API_BASE_URL}、{@code AI_API_KEY}、{@code AI_API_MODEL}、{@code AI_API_MODEL_NAME}：
 *       API 模式配置，密钥只从服务端环境变量读取，禁止下发到前端；</li>
 *   <li>{@code AI_TIMEOUT_SECONDS} / {@code AI_API_TIMEOUT_SECONDS}：两种模式的单次生成超时；</li>
 *   <li>{@code AI_ENABLED}：置为 false 时不发起模型调用，直接走降级路径。</li>
 * </ul>
 */
@ConfigurationProperties(prefix = "app.ai")
@Getter
@Setter
public class AiProperties {

    /** 是否允许调用模型；关闭时两种模式都不发起调用，状态按 DEGRADED 降级 */
    private boolean enabled = true;

    /** 启动时的默认模型模式：local（本地 Ollama）或 api（云端 API），运行期间可热切换 */
    private String mode = "local";

    /** 本地 Ollama 服务基址（不带结尾斜杠） */
    private String baseUrl = "http://127.0.0.1:11434";

    /** 本地模型标识，随报告入库，便于追溯 */
    private String model = "qwen3:4b-instruct-2507-q4_K_M";

    /** 本地模型展示名称 */
    private String modelName = "Qwen3-4B-Instruct-2507";

    /** 本地模式读取超时（秒） */
    private int timeoutSeconds = 60;

    /** 本地模式建立连接超时（秒），避免模型进程未启动时长时间等待 */
    private int connectTimeoutSeconds = 3;

    /** 输入摘要序列化后的字节上限（与 SRS DS15 的 ≤8 KB 一致） */
    private int maxSummaryBytes = 8192;

    /** 生成报告所需的最小有效记录天数，低于该值返回 5003 */
    private int minValidDays = 3;

    /** 模型只选择一个建议 ID；默认不引入随机采样 */
    private double temperature = 0.0;

    /** 最大生成 token 数，需容纳含四项 ID 的短 JSON 对象 */
    private int numPredict = 128;

    /** 云端 API 模式配置（OpenAI Chat Completions 兼容接口） */
    private Api api = new Api();

    /**
     * 云端 API 模式配置。
     */
    @Getter
    @Setter
    public static class Api {

        /** 兼容 OpenAI 接口的服务基址（不含末尾斜杠，代码会追加 /chat/completions） */
        private String baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1";

        /** API 密钥，仅由服务端环境变量 AI_API_KEY 注入，不下发前端、不入库、不入 Git */
        private String apiKey = "";

        /** 模型标识，随报告入库 */
        private String model = "qwen-plus";

        /** 模型展示名称 */
        private String modelName = "通义千问 Qwen-Plus（阿里云百炼）";

        /** API 模式读取超时（秒） */
        private int timeoutSeconds = 30;

        /** API 模式建立连接超时（秒） */
        private int connectTimeoutSeconds = 5;
    }
}
