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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 健身目标预设计划（A7/A8）、个人自定义食物（D8–D10）与后端管理页的集成测试。 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:feature-integration;MODE=MySQL;DATABASE_TO_LOWER=TRUE;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1",
        "logging.level.com.g13.ftdms=INFO"
})
@ActiveProfiles("h2")
@AutoConfigureMockMvc
class FeatureIntegrationTest {

    private static final String API = "/api/v1";
    private static final String PASSWORD = "Testpass123";

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper mapper;

    private String today() {
        return LocalDate.now(ZoneId.of("Asia/Shanghai")).toString();
    }

    private String newUser() throws Exception {
        String name = "f" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        ok(post(API + "/auth/register"), null, Map.of("username", name, "password", PASSWORD));
        return ok(post(API + "/auth/login"), null, Map.of("username", name, "password", PASSWORD))
                .path("token").asText();
    }

    private JsonNode ok(MockHttpServletRequestBuilder request, String bearer, Object body) throws Exception {
        return response(request, bearer, body).path("data");
    }

    private JsonNode response(MockHttpServletRequestBuilder request, String bearer, Object body) throws Exception {
        if (bearer != null) {
            request.header("Authorization", "Bearer " + bearer);
        }
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body));
        }
        String text = mvc.perform(request).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
        return mapper.readTree(text);
    }

    private Map<String, Object> customFood(String name) {
        return Map.of("name", name, "brand", "自制", "kcalPer100g", 120.5, "proteinPer100g", 10.2,
                "carbPer100g", 8.0, "fatPer100g", 4.5, "state", "COOKED", "source", "厨房自测记录");
    }

    @Test
    void presetsRequireLoginAndExposeThreeBeginnerGoals() throws Exception {
        mvc.perform(get(API + "/fitness-goals/presets")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(1002));

        String token = newUser();
        JsonNode presets = ok(get(API + "/fitness-goals/presets"), token, null);
        assertEquals(3, presets.size());
        assertEquals(List.of("MUSCLE_GAIN", "FAT_LOSS", "GENERAL_FITNESS"),
                List.of(presets.get(0).path("goal").asText(), presets.get(1).path("goal").asText(),
                        presets.get(2).path("goal").asText()));
        for (JsonNode preset : presets) {
            assertFalse(preset.path("label").asText().isBlank());
            assertEquals(3, preset.path("sessions").size());
            assertTrue(preset.path("sessions").get(0).path("items").size() >= 5);
            assertFalse(preset.path("planTitle").asText().isBlank());
        }
    }

    @Test
    void selectingGoalBindsStarterPlansIdempotentlyAndUpdatesProfile() throws Exception {
        String token = newUser();
        // 未选择目标前资料中不含 fitnessGoal
        JsonNode before = ok(get(API + "/users/me"), token, null);
        assertTrue(before.path("fitnessGoal").isMissingNode() || before.path("fitnessGoal").isNull());

        // 非法目标 1001
        JsonNode invalid = response(put(API + "/users/me/fitness-goal"), token, Map.of("goal", "BULK"));
        assertEquals(1001, invalid.path("code").asInt());

        JsonNode bound = ok(put(API + "/users/me/fitness-goal"), token, Map.of("goal", "MUSCLE_GAIN"));
        assertEquals("MUSCLE_GAIN", bound.path("goal").asText());
        assertEquals("增肌", bound.path("label").asText());
        assertEquals("增肌入门 · 全身力量三天计划", bound.path("planTitle").asText());
        assertEquals(3, bound.path("createdPlans").size());

        JsonNode profile = ok(get(API + "/users/me"), token, null);
        assertEquals("MUSCLE_GAIN", profile.path("fitnessGoal").asText());
        assertEquals("增肌", profile.path("fitnessGoalLabel").asText());
        assertEquals("增肌入门 · 全身力量三天计划", profile.path("presetPlanTitle").asText());

        // 今天 / 后天 / 大后天各有一条待执行计划
        String from = today();
        String to = LocalDate.parse(from).plusDays(6).toString();
        JsonNode plans = ok(get(API + "/plans").param("from", from).param("to", to), token, null);
        assertEquals(3, plans.size());
        for (JsonNode plan : plans) {
            assertEquals("PLANNED", plan.path("status").asText());
            assertTrue(plan.path("itemCount").asInt() >= 5);
            assertTrue(plan.path("title").asText().startsWith("增肌入门"));
        }
        // 计划详情含动作明细
        long planId = plans.get(0).path("id").asLong();
        JsonNode detail = ok(get(API + "/plans/" + planId), token, null);
        assertTrue(detail.path("items").size() >= 5);
        assertFalse(detail.path("items").get(0).path("exerciseName").asText().isBlank());

        // 同目标重复提交幂等，不重复创建
        JsonNode repeat = ok(put(API + "/users/me/fitness-goal"), token, Map.of("goal", "MUSCLE_GAIN"));
        assertEquals(0, repeat.path("createdPlans").size());
        JsonNode plansAgain = ok(get(API + "/plans").param("from", from).param("to", to), token, null);
        assertEquals(3, plansAgain.size());

        // 更换目标会绑定新预设计划，不删除旧计划
        JsonNode changed = ok(put(API + "/users/me/fitness-goal"), token, Map.of("goal", "FAT_LOSS"));
        assertEquals(3, changed.path("createdPlans").size());
        assertEquals("减脂入门 · 力量 + 有氧三天计划", changed.path("planTitle").asText());
        JsonNode allPlans = ok(get(API + "/plans").param("from", from).param("to", to), token, null);
        assertEquals(6, allPlans.size());

        // 其他用户的目标与计划互不影响
        String other = newUser();
        assertEquals(0, ok(get(API + "/plans").param("from", from).param("to", to), other, null).size());
        assertTrue(ok(get(API + "/users/me"), other, null).path("fitnessGoal").isMissingNode());
    }

    @Test
    void customFoodIsPrivateOwnedAndUsableInDietWithSnapshotHistory() throws Exception {
        String owner = newUser();
        String other = newUser();

        // 校验失败：空名称 1001
        JsonNode bad = response(post(API + "/foods"), owner, Map.of("name", "", "kcalPer100g", 100,
                "proteinPer100g", 10, "carbPer100g", 10, "fatPer100g", 5, "state", "COOKED", "source", "记录"));
        assertEquals(1001, bad.path("code").asInt());

        JsonNode created = ok(post(API + "/foods"), owner, customFood("自制番茄鸡胸"));
        long foodId = created.path("id").asLong();
        assertEquals(0, created.path("isPublic").asInt());
        assertEquals("厨房自测记录", created.path("source").asText());

        // 本人可在列表中检索到
        JsonNode mine = ok(get(API + "/foods").param("keyword", "自制番茄"), owner, null);
        assertEquals(1, mine.path("total").asInt());
        assertEquals(foodId, mine.path("list").get(0).path("id").asLong());
        assertEquals(0, mine.path("list").get(0).path("isPublic").asInt());

        // 他人不可见、不可查、不可改、不可删、不可用于饮食记录
        assertEquals(0, ok(get(API + "/foods").param("keyword", "自制番茄"), other, null).path("total").asInt());
        assertEquals(1004, response(get(API + "/foods/" + foodId), other, null).path("code").asInt());
        assertEquals(1004, response(put(API + "/foods/" + foodId), other, customFood("篡改")).path("code").asInt());
        assertEquals(1004, response(delete(API + "/foods/" + foodId), other, null).path("code").asInt());
        assertEquals(1004, response(post(API + "/diets"), other, Map.of("recordDate", today(),
                "meal", "LUNCH", "foodId", foodId, "grams", 100)).path("code").asInt());

        // 本人修改后用于饮食记录，营养快照由服务端计算
        JsonNode updated = ok(put(API + "/foods/" + foodId), owner, Map.of("name", "自制番茄鸡胸", "brand", "自制",
                "kcalPer100g", 150, "proteinPer100g", 20, "carbPer100g", 6, "fatPer100g", 5,
                "state", "COOKED", "source", "更新后的自测记录"));
        assertEquals("更新后的自测记录", updated.path("source").asText());
        JsonNode diet = ok(post(API + "/diets"), owner, Map.of("recordDate", today(),
                "meal", "LUNCH", "foodId", foodId, "grams", 150));
        assertEquals(225.0, diet.path("snapshotKcal").asDouble(), 0.001);
        assertEquals(30.0, diet.path("snapshotProteinG").asDouble(), 0.001);

        // 公共食物不能通过自定义接口修改或删除
        assertEquals(1004, response(put(API + "/foods/1"), owner, customFood("改名")).path("code").asInt());
        assertEquals(1004, response(delete(API + "/foods/1"), owner, null).path("code").asInt());

        // 删除后不再出现在列表与详情，但历史饮食记录仍可读名称与快照
        ok(delete(API + "/foods/" + foodId), owner, null);
        assertEquals(0, ok(get(API + "/foods").param("keyword", "自制番茄"), owner, null).path("total").asInt());
        assertEquals(1004, response(get(API + "/foods/" + foodId), owner, null).path("code").asInt());
        JsonNode summary = ok(get(API + "/diets/summary").param("date", today()), owner, null);
        JsonNode lunch = summary.path("meals").path("LUNCH").get(0);
        assertEquals("自制番茄鸡胸", lunch.path("foodName").asText());
        assertEquals(225.0, summary.path("kcal").asDouble(), 0.001);
    }

    @Test
    void backendAdminConsoleIsServedOnlyAsStaticPageWhileApiStaysProtected() throws Exception {
        String html = mvc.perform(get("/admin/index.html")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertTrue(html.contains("AI 模型服务"));
        assertTrue(html.contains("/api/v1/ai/settings"));
        assertFalse(html.contains("热切换"));
        mvc.perform(get("/admin/")).andExpect(status().isOk());
        mvc.perform(get("/admin")).andExpect(status().isOk());
        // 页面本身不含数据，设置接口仍需登录令牌
        mvc.perform(get(API + "/ai/settings")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(1002));
    }
}
