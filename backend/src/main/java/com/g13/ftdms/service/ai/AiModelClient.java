package com.g13.ftdms.service.ai;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.g13.ftdms.config.AiProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 模型调用客户端：按当前运行模式路由到本地 Ollama 或云端 API。
 *
 * <p>提示词要求模型依据统计摘要分析当前训练与饮食情况，并给出后续健身建议
 * （总体建议、健身视频推荐、饮食推荐、健身计划推荐）。本地模式调用 Ollama 原生
 * {@code /api/chat}，使用 JSON Schema 约束只输出含 {@code suggestionId}、{@code videoId}、
 * {@code dietId}、{@code planId} 四个枚举字段的 JSON 对象；API 模式调用 OpenAI Chat
 * Completions 兼容接口（默认阿里云百炼 DashScope），使用 {@code response_format=json_object}
 * 约束输出。两种模式返回的正文都只允许是这一个 JSON 对象，由 {@link AiContentGuard}
 * 再做严格校验；任何失败都抛出 {@link AiModelException}，由上层按 DEGRADED 降级，不编造结论。</p>
 */
@Component
public class AiModelClient {
    private static final String SYSTEM_PROMPT = """
            你是健身与饮食管理应用的分析助手。请依据统计摘要分析用户当前的训练与饮食情况，并给出后续健身建议：从允许的枚举里各选一项，包括总体调整建议 suggestionId、健身视频推荐 videoId、饮食推荐 dietId 和健身计划推荐 planId；若摘要含健身目标 fitnessGoal，应优先选择与之匹配的计划与饮食建议。
            最终只返回含 suggestionId、videoId、dietId、planId 四个字段的 JSON 对象，不返回解释、事实、统计值或其他字段。
            """;
    private static final String MODEL_PATTERN = "[A-Za-z0-9._:/-]{1,50}";

    private final AiProperties properties;
    private final ObjectMapper objectMapper;
    private final AiRuntimeConfig runtime;
    private final HttpClient httpClient;

    @Autowired
    public AiModelClient(AiProperties properties, ObjectMapper objectMapper, AiRuntimeConfig runtime) {
        this(properties, objectMapper, runtime, buildHttpClient(properties));
    }

    /** 兼容旧测试的构造方式：运行模式取配置中的默认值，不依赖 Spring 容器 */
    AiModelClient(AiProperties properties, ObjectMapper objectMapper, HttpClient httpClient) {
        this(properties, objectMapper, new AiRuntimeConfig(properties, Clock.systemUTC()), httpClient);
    }

    AiModelClient(AiProperties properties, ObjectMapper objectMapper, AiRuntimeConfig runtime, HttpClient httpClient) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.runtime = runtime;
        this.httpClient = httpClient;
    }

    private static HttpClient buildHttpClient(AiProperties properties) {
        int connect = Math.max(Math.max(properties.getConnectTimeoutSeconds(), 1),
                Math.max(properties.getApi().getConnectTimeoutSeconds(), 1));
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(connect)).build();
    }

    /**
     * 让模型依据摘要选择总体建议、健身视频、饮食推荐与健身计划推荐各一项。
     *
     * @param summaryJson ≤8 KB 的统计摘要 JSON
     * @param allowed     本次允许的四类枚举值
     * @return 模型返回的原始 JSON 文本与实际模型标识
     */
    public Result selectSuggestion(String summaryJson, AiContentGuard.Allowed allowed) {
        if (!properties.isEnabled()) {
            throw new AiModelException("AI 模型调用已关闭（app.ai.enabled=false）");
        }
        AiMode mode = runtime.mode();
        return mode == AiMode.API
                ? selectViaApi(mode, summaryJson, allowed)
                : selectViaLocal(mode, summaryJson, allowed);
    }

    /** 本地 Ollama：/api/chat + JSON Schema 结构化输出 */
    private Result selectViaLocal(AiMode mode, String summaryJson, AiContentGuard.Allowed allowed) {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("model", properties.getModel());
        body.put("stream", false);
        body.put("think", false);
        ArrayNode messages = body.putArray("messages");
        messages.addObject().put("role", "system").put("content", SYSTEM_PROMPT);
        messages.addObject().put("role", "user").put("content", userPrompt(summaryJson, allowed));
        ObjectNode format = body.putObject("format");
        format.put("type", "object");
        format.put("additionalProperties", false);
        ArrayNode required = format.putArray("required");
        ObjectNode schemaProps = format.putObject("properties");
        addEnumField(schemaProps, required, "suggestionId", allowed.suggestions());
        addEnumField(schemaProps, required, "videoId", allowed.videos());
        addEnumField(schemaProps, required, "dietId", allowed.diets());
        addEnumField(schemaProps, required, "planId", allowed.plans());
        ObjectNode options = body.putObject("options");
        options.put("temperature", properties.getTemperature());
        options.put("num_predict", properties.getNumPredict());

        int timeoutSeconds = Math.max(properties.getTimeoutSeconds(), 1);
        HttpRequest request;
        try {
            String baseUrl = properties.getBaseUrl().trim().replaceFirst("/+$", "");
            request = HttpRequest.newBuilder(URI.create(baseUrl + "/api/chat"))
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .header("Content-Type", "application/json; charset=UTF-8")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            objectMapper.writeValueAsString(body), StandardCharsets.UTF_8))
                    .build();
        } catch (IOException | IllegalArgumentException ex) {
            throw new AiModelException("模型请求构建失败", ex);
        }

        // 计时覆盖完整响应（不仅是等待响应头）；失败时不重试或改用自由文本请求。
        HttpResponse<String> response = send(request, timeoutSeconds);
        if (response.statusCode() / 100 != 2) {
            throw new AiModelException("模型服务返回 HTTP " + response.statusCode());
        }

        try {
            JsonNode node = objectMapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(response.body());
            JsonNode message = node == null ? null : node.path("message").path("content");
            if (message == null || !message.isTextual() || message.textValue().isBlank()) {
                throw new AiModelException("模型响应没有建议 JSON");
            }
            if ("length".equals(node.path("done_reason").asText())) {
                throw new AiModelException("模型响应被输出上限截断");
            }
            // 这个字段用于审计而非正文；不回传形似自由文本的上游标识。
            String model = node.path("model").asText("");
            if (!model.matches(MODEL_PATTERN)) {
                model = properties.getModel();
            }
            return new Result(message.textValue(), model, mode);
        } catch (IOException ex) {
            throw new AiModelException("模型响应无法解析");
        }
    }

    private static void addEnumField(ObjectNode properties, ArrayNode required, String name, java.util.List<String> values) {
        required.add(name);
        ObjectNode field = properties.putObject(name);
        field.put("type", "string");
        ArrayNode choices = field.putArray("enum");
        values.forEach(choices::add);
    }

    /** 云端 API：OpenAI 兼容 /chat/completions + response_format=json_object */
    private Result selectViaApi(AiMode mode, String summaryJson, AiContentGuard.Allowed allowed) {
        AiProperties.Api api = properties.getApi();
        String apiKey = blankToEmpty(api.getApiKey()).trim();
        if (apiKey.isEmpty()) {
            throw new AiModelException("API 模式未配置密钥（AI_API_KEY）");
        }
        String baseUrl = blankToEmpty(api.getBaseUrl()).trim().replaceFirst("/+$", "");
        String model = blankToEmpty(api.getModel()).trim();
        if (baseUrl.isEmpty() || model.isEmpty()) {
            throw new AiModelException("API 模式未配置服务地址或模型");
        }

        ObjectNode body = objectMapper.createObjectNode();
        body.put("model", model);
        body.put("stream", false);
        body.put("temperature", properties.getTemperature());
        body.put("max_tokens", properties.getNumPredict());
        ObjectNode responseFormat = body.putObject("response_format");
        responseFormat.put("type", "json_object");
        ArrayNode messages = body.putArray("messages");
        messages.addObject().put("role", "system").put("content", SYSTEM_PROMPT);
        messages.addObject().put("role", "user").put("content", userPrompt(summaryJson, allowed));

        int timeoutSeconds = Math.max(api.getTimeoutSeconds(), 1);
        HttpRequest request;
        try {
            request = HttpRequest.newBuilder(URI.create(baseUrl + "/chat/completions"))
                    .timeout(Duration.ofSeconds(timeoutSeconds))
                    .header("Content-Type", "application/json; charset=UTF-8")
                    .header("Authorization", "Bearer " + apiKey)
                    .POST(HttpRequest.BodyPublishers.ofString(
                            objectMapper.writeValueAsString(body), StandardCharsets.UTF_8))
                    .build();
        } catch (IOException | IllegalArgumentException ex) {
            throw new AiModelException("API 模型请求构建失败", ex);
        }

        HttpResponse<String> response = sendWithNetworkRetry(request, timeoutSeconds);
        if (response.statusCode() / 100 != 2) {
            throw new AiModelException("API 模型服务返回 HTTP " + response.statusCode());
        }

        try {
            JsonNode node = objectMapper.reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(response.body());
            JsonNode choice = node == null ? null : node.path("choices").path(0);
            JsonNode content = choice == null ? null : choice.path("message").path("content");
            if (content == null || !content.isTextual() || content.textValue().isBlank()) {
                throw new AiModelException("API 模型响应没有建议 JSON");
            }
            if ("length".equals(choice.path("finish_reason").asText())) {
                throw new AiModelException("API 模型响应被输出上限截断");
            }
            // 上游返回的模型标识只用于审计，校验不通过时回退到配置的模型名。
            String returnedModel = node.path("model").asText("");
            if (!returnedModel.matches(MODEL_PATTERN)) {
                returnedModel = model;
            }
            return new Result(content.textValue(), returnedModel, mode);
        } catch (IOException ex) {
            throw new AiModelException("API 模型响应无法解析");
        }
    }

    private static String userPrompt(String summaryJson, AiContentGuard.Allowed allowed) {
        return "请分析下列统计摘要中的当前训练与饮食情况，并给出后续健身建议（总体建议、健身视频推荐、饮食推荐、健身计划推荐）。"
                + "\n允许的总体建议 suggestionId：" + String.join("、", allowed.suggestions())
                + "\n允许的健身视频 videoId：" + String.join("、", allowed.videos())
                + "\n允许的饮食推荐 dietId：" + String.join("、", allowed.diets())
                + "\n允许的健身计划 planId：" + String.join("、", allowed.plans())
                + "\n统计摘要（JSON）：\n" + summaryJson;
    }

    private static String blankToEmpty(String value) {
        return value == null ? "" : value;
    }

    /** 发送并等待完整响应；超时、中断或网络异常统一转为 AiModelException。 */
    private HttpResponse<String> send(HttpRequest request, int timeoutSeconds) {
        CompletableFuture<HttpResponse<String>> pending = httpClient.sendAsync(request,
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        try {
            return pending.get(Math.max(timeoutSeconds, 1), TimeUnit.SECONDS);
        } catch (TimeoutException ex) {
            pending.cancel(true);
            throw new AiModelException("模型响应超时", ex);
        } catch (InterruptedException ex) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            throw new AiModelException("模型调用被中断", ex);
        } catch (ExecutionException ex) {
            throw new AiModelException("模型服务不可达或响应超时", ex);
        }
    }

    /** 云端 API 偶发连接重置时重试一次；超时、中断与业务错误不重试，避免拖长等待。 */
    private HttpResponse<String> sendWithNetworkRetry(HttpRequest request, int timeoutSeconds) {
        try {
            return send(request, timeoutSeconds);
        } catch (AiModelException ex) {
            if (ex.getCause() instanceof ExecutionException) {
                return send(request, timeoutSeconds);
            }
            throw ex;
        }
    }

    /**
     * 调用结果。
     *
     * @param content 模型返回的原始 JSON 文本（等待 AiContentGuard 校验）
     * @param model   模型标识（审计用）
     * @param mode    实际调用的模式；测试桩可使用两参构造，此时为 null
     */
    public record Result(String content, String model, AiMode mode) {
        public Result(String content, String model) {
            this(content, model, null);
        }
    }
}
