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
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Ollama /api/chat；结构化输出只允许从本次建议枚举选择一个 ID。 */
@Component
public class AiModelClient {
    private static final String SYSTEM_PROMPT = """
            从允许的 suggestionId 枚举里选一项适合这份统计摘要的一般记录或计划建议。
            最终只返回含 suggestionId 的 JSON 对象，不返回解释、事实、统计值或其他字段。
            """;

    private final AiProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    @Autowired
    public AiModelClient(AiProperties properties, ObjectMapper objectMapper) {
        this(properties, objectMapper, HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(Math.max(properties.getConnectTimeoutSeconds(), 1))).build());
    }

    AiModelClient(AiProperties properties, ObjectMapper objectMapper, HttpClient httpClient) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = httpClient;
    }

    public Result selectSuggestion(String summaryJson, List<String> allowedIds) {
        if (!properties.isEnabled()) {
            throw new AiModelException("AI 模型调用已关闭（app.ai.enabled=false）");
        }

        ObjectNode body = objectMapper.createObjectNode();
        body.put("model", properties.getModel());
        body.put("stream", false);
        body.put("think", false);
        ArrayNode messages = body.putArray("messages");
        messages.addObject().put("role", "system").put("content", SYSTEM_PROMPT);
        messages.addObject().put("role", "user").put("content", "允许的建议 ID：" + String.join("、", allowedIds)
                + "\n统计摘要（JSON）：\n" + summaryJson);
        ObjectNode format = body.putObject("format");
        format.put("type", "object");
        format.put("additionalProperties", false);
        format.putArray("required").add("suggestionId");
        ObjectNode field = format.putObject("properties").putObject("suggestionId");
        field.put("type", "string");
        ArrayNode choices = field.putArray("enum");
        allowedIds.forEach(choices::add);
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
        CompletableFuture<HttpResponse<String>> pending = httpClient.sendAsync(request,
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        HttpResponse<String> response;
        try {
            response = pending.get(timeoutSeconds, TimeUnit.SECONDS);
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
            if (!model.matches("[A-Za-z0-9._:/-]{1,50}")) {
                model = properties.getModel();
            }
            return new Result(message.textValue(), model);
        } catch (IOException ex) {
            throw new AiModelException("模型响应无法解析");
        }
    }

    public record Result(String content, String model) {
    }
}
