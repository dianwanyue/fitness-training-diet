package com.g13.ftdms;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * AI 模型模式设置接口的权限与热切换集成测试。
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:ftdms-ai-settings;MODE=MySQL;DATABASE_TO_LOWER=TRUE;"
                + "CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1",
        "app.ai.api.api-key=test-key"
})
@ActiveProfiles("h2")
@AutoConfigureMockMvc
class AiSettingsIntegrationTest {

    private static final String PASSWORD = "Passw0rd123";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    private String login(String username, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", username, "password", password))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andReturn();
        JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        return body.path("data").path("token").asText();
    }

    private String newUserToken() throws Exception {
        String username = "s" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("username", username, "password", PASSWORD))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));
        return login(username, PASSWORD);
    }

    private String modeJson(String mode) throws Exception {
        return objectMapper.writeValueAsString(Map.of("mode", mode));
    }

    @Test
    void onlyAdminCanHotSwitchAndSwitchTakesEffectImmediately() throws Exception {
        // 未登录不可读取设置
        mockMvc.perform(get("/api/v1/ai/settings"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(1002));

        String userToken = newUserToken();
        mockMvc.perform(get("/api/v1/ai/settings").header("Authorization", "Bearer " + userToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.mode").value("LOCAL"))
                .andExpect(jsonPath("$.data.apiConfigured").value(true))
                .andExpect(jsonPath("$.data.apiModel").value("qwen-plus"))
                .andExpect(jsonPath("$.data.switchedAt").doesNotExist());

        // 普通用户尝试切换被拒绝，且模式保持不变
        mockMvc.perform(put("/api/v1/ai/settings")
                        .header("Authorization", "Bearer " + userToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(modeJson("api")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(1003));
        mockMvc.perform(get("/api/v1/ai/settings").header("Authorization", "Bearer " + userToken))
                .andExpect(jsonPath("$.data.mode").value("LOCAL"));

        // 管理员热切换到 API，立即生效且不重启
        String adminToken = login("admin", "Admin@12345");
        mockMvc.perform(put("/api/v1/ai/settings")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(modeJson("api")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.mode").value("API"))
                .andExpect(jsonPath("$.data.switchedBy").value("admin"))
                .andExpect(jsonPath("$.data.switchedAt").isNotEmpty());

        // 普通用户紧接着读取到新模型，且响应绝不含 API 密钥
        String settingsBody = mockMvc.perform(get("/api/v1/ai/settings")
                        .header("Authorization", "Bearer " + userToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.mode").value("API"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertEquals(false, settingsBody.contains("test-key"));

        // 管理员可切回本地模式
        mockMvc.perform(put("/api/v1/ai/settings")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(modeJson("local")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.mode").value("LOCAL"));

        // 非法模式返回 1001
        mockMvc.perform(put("/api/v1/ai/settings")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(modeJson("cloud")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(1001));
    }
}
