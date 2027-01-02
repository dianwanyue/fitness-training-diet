package com.g13.ftdms.service.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.g13.ftdms.config.AiProperties;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.io.ByteArrayOutputStream;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 固定 HTTP 合约，不开测试服务器、不向外发送请求。 */
class AiModelClientTest {
    private final HttpClient http = mock(HttpClient.class);
    private final ObjectMapper mapper = new ObjectMapper();
    private final AiProperties properties = new AiProperties();
    private final AiModelClient client = new AiModelClient(properties, mapper, http);
    private final AiContentGuard.Allowed allowed = new AiContentGuard.Allowed(
            List.of("LOG_MEALS", "KEEP_LOGGING"),
            List.of("VIDEO_STRENGTH_FORM", "VIDEO_CARDIO_BEGINNER"),
            List.of("DIET_PORTION_REGULAR", "DIET_PROTEIN_EACH_MEAL"),
            List.of("PLAN_MUSCLE_GAIN_3D", "PLAN_FAT_LOSS_COMBO"));
    private static final String SELECTION = "{\"suggestionId\":\"LOG_MEALS\",\"videoId\":\"VIDEO_STRENGTH_FORM\","
            + "\"dietId\":\"DIET_PORTION_REGULAR\",\"planId\":\"PLAN_MUSCLE_GAIN_3D\"}";
    private static final String SELECTION_JSON = SELECTION.replace("\"", "\\\"");

    @Test
    void sendsStrictSchemaAndReadsOnlyChatResponse() throws Exception {
        properties.setModel("qwen3:4b-test");
        respond(200, "{\"model\":\"qwen3:4b-test\",\"message\":{\"content\":\"" + SELECTION_JSON + "\"}}");
        AiModelClient.Result result = client.selectSuggestion("{\"validDays\":3}", allowed);
        assertEquals(SELECTION, result.content());
        assertEquals("qwen3:4b-test", result.model());
        ArgumentCaptor<HttpRequest> request = ArgumentCaptor.forClass(HttpRequest.class);
        verify(http).sendAsync(request.capture(), any());
        assertEquals(Duration.ofSeconds(60), request.getValue().timeout().orElseThrow());
        assertEquals("/api/chat", request.getValue().uri().getPath());
        JsonNode sent = mapper.readTree(bodyOf(request.getValue()));
        assertEquals("qwen3:4b-test", sent.path("model").asText());
        assertEquals(mapper.readTree("false"), sent.path("stream"));
        assertEquals(mapper.readTree("false"), sent.path("think"));
        assertEquals(128, sent.path("options").path("num_predict").asInt());
        assertEquals(mapper.readTree("""
                {"type":"object","additionalProperties":false,"required":["suggestionId","videoId","dietId","planId"],
                 "properties":{
                   "suggestionId":{"type":"string","enum":["LOG_MEALS","KEEP_LOGGING"]},
                   "videoId":{"type":"string","enum":["VIDEO_STRENGTH_FORM","VIDEO_CARDIO_BEGINNER"]},
                   "dietId":{"type":"string","enum":["DIET_PORTION_REGULAR","DIET_PROTEIN_EACH_MEAL"]},
                   "planId":{"type":"string","enum":["PLAN_MUSCLE_GAIN_3D","PLAN_FAT_LOSS_COMBO"]}}}
                """), sent.path("format"));
        String prompt = sent.path("messages").get(1).path("content").asText();
        assertTrue(prompt.contains("{\"validDays\":3}"));
        assertTrue(prompt.contains("健身视频推荐"));
        assertTrue(prompt.contains("VIDEO_STRENGTH_FORM"));
        assertTrue(sent.path("messages").get(0).path("content").asText().contains("健身视频推荐"));
    }

    @Test
    void rejectsNon2xxBlankOutputGenerateFallbackAndTruncation() {
        respond(500, "{\"error\":\"boom\"}");
        AiModelException ex = assertThrows(AiModelException.class, this::select);
        assertTrue(ex.getMessage().contains("500"));
        for (String body : List.of("{\"message\":{\"content\":\" \"}}", "{\"response\":\"legacy\"}",
                "{\"done_reason\":\"length\",\"message\":{\"content\":\"partial\"}}")) {
            respond(200, body);
            assertThrows(AiModelException.class, this::select);
        }
    }

    @Test
    void disabledMakesNoRequestAndElapsedDeadlineCancelsPendingResponse() {
        properties.setEnabled(false);
        assertThrows(AiModelException.class, this::select);
        verifyNoInteractions(http);
        properties.setEnabled(true);
        properties.setTimeoutSeconds(1);
        CompletableFuture<HttpResponse<String>> pending = new CompletableFuture<>();
        when(http.sendAsync(any(), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<String>>any())).thenReturn(pending);
        assertThrows(AiModelException.class, this::select);
        assertTrue(pending.isCancelled());
    }

    @Test
    void apiModeUsesOpenAiCompatibleChatCompletions() throws Exception {
        AiProperties apiProps = new AiProperties();
        apiProps.setMode("api");
        apiProps.getApi().setApiKey("test-key");
        apiProps.getApi().setBaseUrl("https://dashscope.example/compatible-mode/v1/");
        apiProps.getApi().setModel("qwen-plus");
        apiProps.getApi().setTimeoutSeconds(30);
        AiModelClient apiClient = new AiModelClient(apiProps, mapper, http);
        respond(200, "{\"model\":\"qwen-plus\",\"choices\":[{\"index\":0,"
                + "\"message\":{\"role\":\"assistant\",\"content\":\"" + SELECTION_JSON + "\"},"
                + "\"finish_reason\":\"stop\"}]}");

        AiModelClient.Result result = apiClient.selectSuggestion("{\"validDays\":3}", allowed);

        assertEquals(SELECTION, result.content());
        assertEquals("qwen-plus", result.model());
        assertEquals(AiMode.API, result.mode());
        ArgumentCaptor<HttpRequest> request = ArgumentCaptor.forClass(HttpRequest.class);
        verify(http).sendAsync(request.capture(), any());
        assertEquals("https://dashscope.example/compatible-mode/v1/chat/completions",
                request.getValue().uri().toString());
        assertEquals("Bearer test-key", request.getValue().headers().firstValue("Authorization").orElse(""));
        assertEquals(Duration.ofSeconds(30), request.getValue().timeout().orElseThrow());
        JsonNode sent = mapper.readTree(bodyOf(request.getValue()));
        assertEquals("qwen-plus", sent.path("model").asText());
        assertEquals(mapper.readTree("false"), sent.path("stream"));
        assertEquals("json_object", sent.path("response_format").path("type").asText());
        assertEquals(128, sent.path("max_tokens").asInt());
        assertEquals(0.0, sent.path("temperature").asDouble());
        assertTrue(sent.path("messages").get(0).path("content").asText().contains("suggestionId"));
        assertTrue(sent.path("messages").get(0).path("content").asText().contains("健身计划推荐"));
        assertTrue(sent.path("messages").get(1).path("content").asText().contains("LOG_MEALS"));
    }

    @Test
    void apiModeRequiresKeyAndRejectsInvalidResponses() {
        AiProperties apiProps = new AiProperties();
        apiProps.setMode("api");
        apiProps.getApi().setApiKey("test-key");
        AiModelClient apiClient = new AiModelClient(apiProps, mapper, http);

        for (String body : List.of(
                "{\"choices\":[]}",
                "{\"choices\":[{\"message\":{\"content\":\" \"},\"finish_reason\":\"stop\"}]}",
                "{\"choices\":[{\"message\":{\"content\":\"" + SELECTION_JSON + "\"},"
                        + "\"finish_reason\":\"length\"}]}",
                "not-json")) {
            respond(200, body);
            assertThrows(AiModelException.class, () -> apiClient.selectSuggestion("{}", allowed));
        }
        respond(401, "{\"error\":{\"message\":\"invalid api key\"}}");
        AiModelException unauthorized = assertThrows(AiModelException.class,
                () -> apiClient.selectSuggestion("{}", allowed));
        assertTrue(unauthorized.getMessage().contains("401"));
        assertFalse(unauthorized.getMessage().contains("test-key"));

        AiProperties noKey = new AiProperties();
        noKey.setMode("api");
        AiModelClient missingKeyClient = new AiModelClient(noKey, mapper, http);
        assertThrows(AiModelException.class, () -> missingKeyClient.selectSuggestion("{}", allowed));
    }

    private AiModelClient.Result select() {
        return client.selectSuggestion("{}", allowed);
    }

    @SuppressWarnings("unchecked")
    private void respond(int status, String body) {
        HttpResponse<String> response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(status);
        when(response.body()).thenReturn(body);
        when(http.sendAsync(any(), org.mockito.ArgumentMatchers.<HttpResponse.BodyHandler<String>>any()))
                .thenReturn(CompletableFuture.completedFuture(response));
    }

    private static String bodyOf(HttpRequest request) throws Exception {
        CompletableFuture<String> content = new CompletableFuture<>();
        request.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<>() {
            final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            public void onSubscribe(Flow.Subscription sub) { sub.request(Long.MAX_VALUE); }
            public void onNext(ByteBuffer item) {
                byte[] value = new byte[item.remaining()];
                item.get(value);
                bytes.writeBytes(value);
            }
            public void onError(Throwable error) { content.completeExceptionally(error); }
            public void onComplete() { content.complete(bytes.toString(StandardCharsets.UTF_8)); }
        });
        return content.get(2, TimeUnit.SECONDS);
    }
}
