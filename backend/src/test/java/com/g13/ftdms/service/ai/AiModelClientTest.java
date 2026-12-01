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

    @Test
    void sendsStrictSchemaAndReadsOnlyChatResponse() throws Exception {
        properties.setModel("qwen3:4b-test");
        respond(200, "{\"model\":\"qwen3:4b-test\",\"message\":{\"content\":\"{\\\"suggestionId\\\":\\\"LOG_MEALS\\\"}\"}}");
        AiModelClient.Result result = client.selectSuggestion("{\"validDays\":3}", List.of("LOG_MEALS", "KEEP_LOGGING"));
        assertEquals("{\"suggestionId\":\"LOG_MEALS\"}", result.content());
        assertEquals("qwen3:4b-test", result.model());
        ArgumentCaptor<HttpRequest> request = ArgumentCaptor.forClass(HttpRequest.class);
        verify(http).sendAsync(request.capture(), any());
        assertEquals(Duration.ofSeconds(60), request.getValue().timeout().orElseThrow());
        assertEquals("/api/chat", request.getValue().uri().getPath());
        JsonNode sent = mapper.readTree(bodyOf(request.getValue()));
        assertEquals("qwen3:4b-test", sent.path("model").asText());
        assertEquals(mapper.readTree("false"), sent.path("stream"));
        assertEquals(mapper.readTree("false"), sent.path("think"));
        assertEquals(64, sent.path("options").path("num_predict").asInt());
        assertEquals(mapper.readTree("""
                {"type":"object","additionalProperties":false,"required":["suggestionId"],
                 "properties":{"suggestionId":{"type":"string","enum":["LOG_MEALS","KEEP_LOGGING"]}}}
                """), sent.path("format"));
        assertTrue(sent.path("messages").get(1).path("content").asText().contains("{\"validDays\":3}"));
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

    private AiModelClient.Result select() {
        return client.selectSuggestion("{}", List.of("KEEP_LOGGING"));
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
