package com.g13.ftdms;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.g13.ftdms.entity.AiReport;
import com.g13.ftdms.repository.AiReportRepository;
import com.g13.ftdms.service.ai.AiContentGuard;
import com.g13.ftdms.service.ai.AiModelClient;
import com.g13.ftdms.service.ai.AiModelException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * AI 分析接口族 G1–G7 的接口级集成测试。
 *
 * <p>用独立的 H2 内存库启动上下文，模型客户端由 Mockito 替换：
 * 成功、降级、未授权、数据不足、区间非法、跨账号隔离与删除后不可见
 * 都在接口层验证，不改动演示用的文件库。</p>
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:ftdms-ai;MODE=MySQL;DATABASE_TO_LOWER=TRUE;"
                + "CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1"
})
@ActiveProfiles("h2")
@AutoConfigureMockMvc
class AiApiIntegrationTest {

    private static final String SCOPE = "BODY_DIET_TRAINING_30D";
    private static final String PASSWORD = "Passw0rd123";

    private static final String MODEL_SELECTION = "{\"suggestionId\":\"LOG_MEALS\",\"videoId\":\"VIDEO_STRENGTH_FORM\","
            + "\"dietId\":\"DIET_PORTION_REGULAR\",\"planId\":\"PLAN_MUSCLE_GAIN_3D\"}";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private AiReportRepository reports;

    @MockBean
    private AiModelClient modelClient;

    /** 注册并登录一个全新账户，返回令牌 */
    private String newUser() throws Exception {
        String username = "ai" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("username", username, "password", PASSWORD))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));
        String body = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("username", username, "password", PASSWORD))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return objectMapper.readTree(body).path("data").path("token").asText();
    }

    private String json(Object value) throws Exception {
        return objectMapper.writeValueAsString(value);
    }

    private JsonNode read(org.springframework.test.web.servlet.ResultActions actions) throws Exception {
        String body = actions.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return objectMapper.readTree(body);
    }

    /** 在当前用户下写入最近三天的体重记录，使有效天数达到 3 天 */
    private void seedThreeDays(String token) throws Exception {
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        for (int offset = 0; offset < 3; offset++) {
            mockMvc.perform(put("/api/v1/body-records")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json(Map.of("recordDate", today.minusDays(offset).toString(),
                                    "weightKg", 70.5))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(0));
        }
    }

    @Test
    @DisplayName("G1–G3：授权查询、幂等授予与撤回，重复撤回返回 5001")
    void consentLifecycle() throws Exception {
        String token = newUser();

        mockMvc.perform(get("/api/v1/ai/consent").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.granted").value(false))
                .andExpect(jsonPath("$.data.scope").value(SCOPE))
                .andExpect(jsonPath("$.data.grantedAt").doesNotExist());

        String first = read(mockMvc.perform(post("/api/v1/ai/consent")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("scope", SCOPE))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.granted").value(true))).path("data").path("grantedAt").asText();

        // 首版只允许一个范围：非法取值 1001，且带字段级错误
        mockMvc.perform(post("/api/v1/ai/consent")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("scope", "ALL_DATA"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1001))
                .andExpect(jsonPath("$.data.errors[0].field").value("scope"));

        // 重复授权幂等：不新增记录、授权时间不变
        mockMvc.perform(post("/api/v1/ai/consent")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("scope", SCOPE))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.granted").value(true))
                .andExpect(jsonPath("$.data.grantedAt").value(first));

        mockMvc.perform(delete("/api/v1/ai/consent").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.granted").value(false))
                .andExpect(jsonPath("$.data.revokedAt").isNotEmpty());

        // 已撤回后再撤回：无有效授权 → 5001
        mockMvc.perform(delete("/api/v1/ai/consent").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(5001));
    }

    @Test
    @DisplayName("G4：未授权 5001、区间非法 1001、有效记录不足 5003，均不落库")
    void generateGuards() throws Exception {
        String token = newUser();

        // 未授权
        mockMvc.perform(post("/api/v1/ai/reports")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("periodDays", 7))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(5001));

        mockMvc.perform(post("/api/v1/ai/consent")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("scope", SCOPE))))
                .andExpect(jsonPath("$.code").value(0));

        // 区间只能是 7 或 30
        mockMvc.perform(post("/api/v1/ai/reports")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("periodDays", 15))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1001));

        // 空白账户：有效记录 0 天
        mockMvc.perform(post("/api/v1/ai/reports")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("periodDays", 7))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(5003));

        // 请求体可省略：缺省 30 天，空账户同样按数据不足处理
        mockMvc.perform(post("/api/v1/ai/reports").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(5003));

        // 失败路径不产生报告
        mockMvc.perform(get("/api/v1/ai/reports").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
    }

    @Test
    @DisplayName("G4–G6：成功生成五段正文，历史与详情可读且带输入摘要")
    void generateSuccessThenListAndDetail() throws Exception {
        when(modelClient.selectSuggestion(anyString(), any(AiContentGuard.Allowed.class)))
                .thenReturn(new AiModelClient.Result(MODEL_SELECTION, "qwen3:test"));

        String token = newUser();
        mockMvc.perform(post("/api/v1/ai/consent")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("scope", SCOPE))))
                .andExpect(jsonPath("$.code").value(0));
        seedThreeDays(token);

        JsonNode created = read(mockMvc.perform(post("/api/v1/ai/reports")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("periodDays", 7))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.status").value("SUCCESS"))
                .andExpect(jsonPath("$.data.periodDays").value(7))
                .andExpect(jsonPath("$.data.validDays").value(3))
                .andExpect(jsonPath("$.data.modelVersion").value("qwen3:test"))
                .andExpect(jsonPath("$.data.notice").isNotEmpty())).path("data");

        long id = created.path("id").asLong();
        assertTrue(id > 0);
        String body = created.path("content").asText();
        assertTrue(body.contains("统计区间：" + created.path("periodStart").asText() + " 至 " + created.path("periodEnd").asText()));
        assertTrue(body.contains("可以优先补齐餐次和份量记录"));
        assertTrue(body.contains("健身视频推荐："));
        assertTrue(body.contains("饮食推荐："));
        assertTrue(body.contains("健身计划推荐："));
        assertFalse(body.contains("FTDMS:ADVICE"));
        assertTrue(reports.findById(id).orElseThrow().getContent().startsWith("\u001fFTDMS:ADVICE:2:"));

        mockMvc.perform(get("/api/v1/ai/reports").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.list[0].id").value(id))
                .andExpect(jsonPath("$.data.list[0].status").value("SUCCESS"))
                .andExpect(jsonPath("$.data.list[0].periodDays").value(7));

        JsonNode detail = read(mockMvc.perform(get("/api/v1/ai/reports/" + id)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))).path("data");
        // 详情带 DS15 输入摘要：有效天数与训练口径可追溯
        assertEquals(3, detail.path("summaryJson").path("validDays").asInt());
        assertTrue(detail.path("summaryJson").path("training").has("plannedCount"));
        assertTrue(detail.path("summaryJson").path("training").has("completedCount"));
        assertEquals(3, detail.path("summaryJson").path("weight").path("validDays").asInt());
        assertTrue(detail.path("summaryJson").path("notices").isArray());
        // 摘要不含身份信息
        assertFalse(detail.path("summaryJson").toString().contains("username"));
        assertEquals(body, detail.path("content").asText());
        assertEquals(created.path("createdAt"), detail.path("createdAt"));

        // 模拟旧数据库中的自由正文（包括可伪装成旧 trim 后标记的字符串）。
        AiReport legacy = reports.findById(id).orElseThrow();
        legacy.setContent("FTDMS:ADVICE:1:LOG_MEALS\n【训练执行】完成率 50%。");
        reports.saveAndFlush(legacy);
        mockMvc.perform(get("/api/v1/ai/reports").header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.data.list[0].status").value("DEGRADED"));
        JsonNode legacyDetail = read(mockMvc.perform(get("/api/v1/ai/reports/" + id)
                        .header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.data.status").value("DEGRADED"))
                .andExpect(jsonPath("$.data.content").value(""))).path("data");
        assertTrue(legacyDetail.path("notice").asText().contains("不展示原有解释"));
        assertEquals(detail.path("summaryJson"), legacyDetail.path("summaryJson"));
        mockMvc.perform(delete("/api/v1/ai/reports/" + id).header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.code").value(0));
    }

    @Test
    void invalidSuggestionDegradesWithoutRenderingOrStoringAnyModelOutput() throws Exception {
        when(modelClient.selectSuggestion(anyString(), any(AiContentGuard.Allowed.class))).thenReturn(new AiModelClient.Result(
                MODEL_SELECTION.replace("}", ",\"text\":\"错误解释\"}"), "qwen3:test"));
        String owner = newUser();
        grant(owner);
        seedThreeDays(owner);
        JsonNode created = read(mockMvc.perform(post("/api/v1/ai/reports").header("Authorization", "Bearer " + owner))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.status").value("DEGRADED"))
                .andExpect(jsonPath("$.data.content").value(""))).path("data");
        assertEquals("", reports.findById(created.path("id").asLong()).orElseThrow().getContent());
        mockMvc.perform(get("/api/v1/ai/reports/" + created.path("id").asLong()).header("Authorization", "Bearer " + owner))
                .andExpect(jsonPath("$.data.summaryJson.validDays").value(3));
    }

    @Test
    void revokingAndRegrantingDuringModelCallDoesNotAllowOldRequestToSave() throws Exception {
        String owner = newUser();
        grant(owner);
        seedThreeDays(owner);
        when(modelClient.selectSuggestion(anyString(), any(AiContentGuard.Allowed.class))).thenAnswer(ignored -> {
            mockMvc.perform(delete("/api/v1/ai/consent").header("Authorization", "Bearer " + owner))
                    .andExpect(jsonPath("$.code").value(0));
            grant(owner);
            return new AiModelClient.Result(MODEL_SELECTION, "qwen3:test");
        });
        mockMvc.perform(post("/api/v1/ai/reports").header("Authorization", "Bearer " + owner))
                .andExpect(jsonPath("$.code").value(5001));
        mockMvc.perform(get("/api/v1/ai/reports").header("Authorization", "Bearer " + owner))
                .andExpect(jsonPath("$.data.total").value(0));
    }

    private void grant(String token) throws Exception {
        mockMvc.perform(post("/api/v1/ai/consent").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(json(Map.of("scope", SCOPE))))
                .andExpect(jsonPath("$.code").value(0));
    }

    @Test
    @DisplayName("模型失败按 DEGRADED 落库；删除后不可见；跨账号返回 1004")
    void degradedDeleteAndIsolation() throws Exception {
        when(modelClient.selectSuggestion(anyString(), any(AiContentGuard.Allowed.class)))
                .thenThrow(new AiModelException("connect timed out"));

        String owner = newUser();
        mockMvc.perform(post("/api/v1/ai/consent")
                        .header("Authorization", "Bearer " + owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("scope", SCOPE))))
                .andExpect(jsonPath("$.code").value(0));
        seedThreeDays(owner);

        JsonNode report = read(mockMvc.perform(post("/api/v1/ai/reports")
                        .header("Authorization", "Bearer " + owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json(Map.of("periodDays", 30))))
                .andExpect(status().isOk())
                // 模型失败不返回 5xx/5002，而是 200 + DEGRADED，统计值保留
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.status").value("DEGRADED"))
                .andExpect(jsonPath("$.data.content").value(""))
                .andExpect(jsonPath("$.data.notice").isNotEmpty())).path("data");
        long id = report.path("id").asLong();

        mockMvc.perform(get("/api/v1/ai/reports/" + id).header("Authorization", "Bearer " + owner))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.status").value("DEGRADED"))
                .andExpect(jsonPath("$.data.summaryJson.validDays").value(3));

        // 其他账户既看不到也不能删
        String other = newUser();
        mockMvc.perform(get("/api/v1/ai/reports/" + id).header("Authorization", "Bearer " + other))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1004));
        mockMvc.perform(delete("/api/v1/ai/reports/" + id).header("Authorization", "Bearer " + other))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1004));

        mockMvc.perform(delete("/api/v1/ai/reports/" + id).header("Authorization", "Bearer " + owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data").doesNotExist());

        mockMvc.perform(get("/api/v1/ai/reports/" + id).header("Authorization", "Bearer " + owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1004));
    }
}
