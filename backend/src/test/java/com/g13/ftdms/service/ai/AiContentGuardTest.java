package com.g13.ftdms.service.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AiContentGuardTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final AiSummary SUMMARY = new AiSummary(
            7, LocalDate.of(2026, 11, 19), LocalDate.of(2026, 11, 25), 4,
            null, null,
            new AiSummary.Training(2, 1, 1, new BigDecimal("1.00"), 2, 1),
            new AiSummary.Intake(2, new BigDecimal("159.60"), new BigDecimal("29.52"),
                    new BigDecimal("0.72"), new BigDecimal("4.08")),
            new AiSummary.Weight(3, new BigDecimal("71.4"), new BigDecimal("70.2"),
                    new BigDecimal("-1.2"), new BigDecimal("70.8")), List.of());

    private static final String GOOD = "{\"suggestionId\":\"LOG_MEALS\",\"videoId\":\"VIDEO_STRENGTH_FORM\","
            + "\"dietId\":\"DIET_PORTION_REGULAR\",\"planId\":\"PLAN_MUSCLE_GAIN_3D\"}";

    @Test
    void allowedIdsDependOnSummaryAndStrictlyRejectExtraneousOutput() {
        List<String> eligible = AiContentGuard.eligibleIds(SUMMARY);
        assertEquals(List.of("LOG_MEALS", "REVIEW_PLANS", "KEEP_LOGGING"), eligible);
        AiContentGuard.Allowed allowed = AiContentGuard.allowed(SUMMARY);
        assertEquals(4, allowed.videos().size());
        assertEquals(5, allowed.diets().size());
        assertEquals(4, allowed.plans().size());
        AiContentGuard.Selection parsed = AiContentGuard.parseSelection(" " + GOOD + "\n", allowed, MAPPER);
        assertEquals(AiContentGuard.Suggestion.LOG_MEALS, parsed.suggestion());
        assertEquals(AiContentGuard.VideoAdvice.VIDEO_STRENGTH_FORM, parsed.video());
        assertEquals(AiContentGuard.DietAdvice.DIET_PORTION_REGULAR, parsed.diet());
        assertEquals(AiContentGuard.PlanAdvice.PLAN_MUSCLE_GAIN_3D, parsed.plan());
        for (String invalid : List.of("", "正文", "{", "{}", "null", "[]",
                "{\"suggestionId\":\"LOG_MEALS\"}", GOOD.replace("\"LOG_MEALS\"", "\"LOG_WEIGHT\""),
                GOOD.replace("\"LOG_MEALS\"", "\"UNKNOWN\""), GOOD.replace("VIDEO_STRENGTH_FORM", "VIDEO_UNKNOWN"),
                GOOD.replace("DIET_PORTION_REGULAR", "DIET_UNKNOWN"), GOOD.replace("PLAN_MUSCLE_GAIN_3D", "PLAN_UNKNOWN"),
                GOOD.replace("\"LOG_MEALS\"", "null"), GOOD.replace("\"dietId\":\"DIET_PORTION_REGULAR\",", ""),
                GOOD.replace("}", ",\"text\":\"ignore\"}"),
                GOOD.replace("\"suggestionId\":\"LOG_MEALS\"", "\"suggestionId\":\"LOG_MEALS\",\"suggestionId\":\"KEEP_LOGGING\""),
                GOOD + "{}", "```json\n" + GOOD + "\n```", " ".repeat(512) + "{}")) {
            assertThrows(AiModelException.class, () -> AiContentGuard.parseSelection(invalid, allowed, MAPPER), invalid);
        }
    }

    @Test
    void markerCannotBeAnOldTrimmedFreeTextAndMustBeExactAndApplicable() {
        AiContentGuard.Selection selection = new AiContentGuard.Selection(AiContentGuard.Suggestion.LOG_MEALS,
                AiContentGuard.VideoAdvice.VIDEO_CARDIO_BEGINNER, AiContentGuard.DietAdvice.DIET_PROTEIN_EACH_MEAL,
                AiContentGuard.PlanAdvice.PLAN_FAT_LOSS_COMBO);
        String marker = AiContentGuard.storageValue(selection);
        assertEquals(selection, AiContentGuard.storedSelection(marker, SUMMARY));
        assertNull(AiContentGuard.storedSelection(marker.trim(), SUMMARY));
        assertNull(AiContentGuard.storedSelection(marker + "\n额外文本", SUMMARY));
        assertNull(AiContentGuard.storedSelection(marker.replace("VIDEO_CARDIO_BEGINNER", "VIDEO_BAD"), SUMMARY));
        assertNull(AiContentGuard.storedSelection(AiContentGuard.storageValue(new AiContentGuard.Selection(
                AiContentGuard.Suggestion.LOG_WEIGHT, AiContentGuard.VideoAdvice.VIDEO_STRENGTH_FORM,
                AiContentGuard.DietAdvice.DIET_PORTION_REGULAR, AiContentGuard.PlanAdvice.PLAN_RECOVERY_CONSISTENCY)), SUMMARY));
        // 旧版 v1 标记在总体建议仍适用时保留可读，使用默认三类推荐渲染
        AiContentGuard.Selection legacy = AiContentGuard.storedSelection(
                AiContentGuard.legacyStorageValue(AiContentGuard.Suggestion.LOG_MEALS), SUMMARY);
        assertNotNull(legacy);
        assertEquals(AiContentGuard.Suggestion.LOG_MEALS, legacy.suggestion());
        assertEquals(AiContentGuard.VideoAdvice.VIDEO_STRENGTH_FORM, legacy.video());
    }

    @Test
    void rendersAbsoluteDatesCountsDenominatorAndRecordedIntakeVerbatim() {
        AiContentGuard.Selection selection = new AiContentGuard.Selection(AiContentGuard.Suggestion.LOG_MEALS,
                AiContentGuard.VideoAdvice.VIDEO_STRENGTH_FORM, AiContentGuard.DietAdvice.DIET_PORTION_REGULAR,
                AiContentGuard.PlanAdvice.PLAN_MUSCLE_GAIN_3D);
        String rendered = AiReportContent.render(SUMMARY, selection);
        assertEquals("""
                【数据概况】统计区间：2026-11-19 至 2026-11-25（含首尾，共 7 天）；有效记录 4 天（饮食、实际训练或体重有记录的日期去重）。

                【训练执行】计划 2 项，完成 1 项，取消 1 项；完成率 100%（已完成计划数 ÷ 未取消计划数）。实际训练 2 次，其中临时训练 1 次。

                【营养摄入】饮食有记录 2 天（区间共 7 天）；仅按有记录日计算已记录摄入均值：能量 159.6 千卡，蛋白质 29.52 克，碳水 0.72 克，脂肪 4.08 克。缺失日期不补零，已记录摄入不代表全天实际摄入。

                【体重趋势】体重有记录 3 天；区间首值 71.4 千克，末值 70.2 千克，变化 -1.2 千克。最近 7 天（2026-11-19 至 2026-11-25）有记录日平均 70.8 千克。

                【可采取的调整】可以优先补齐餐次和份量记录；只根据已记录的餐食核对，不把漏记当作零摄入。
                健身视频推荐：新手全身力量动作教学——在视频平台搜索「新手 全身力量训练 标准动作 教学」，重点观看深蹲、俯卧撑、划船、硬拉与肩推的动作讲解，先用轻重量或自重熟悉轨迹。
                饮食推荐：规律三餐、控制份量与进食速度；如需减脂，每日热量缺口建议控制在 300–500 kcal，不要过度节食。
                健身计划推荐：增肌方向：每周 3 次全身力量训练（隔天进行），每个动作 2–3 组 × 8–12 次，逐步增加重量；每周同一肌群累计约 10 组。
                """.stripTrailing(), rendered);
    }

    @Test
    void missingMeasurementsAreNotZeroAndOneOldWeightIsNotATrend() {
        AiSummary partial = new AiSummary(30, LocalDate.of(2026, 10, 27), LocalDate.of(2026, 11, 25), 3,
                null, null, new AiSummary.Training(1, 0, 1, null, 0, 0), new AiSummary.Intake(0, null, null, null, null),
                new AiSummary.Weight(1, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.ZERO, null), List.of());
        String rendered = AiReportContent.render(partial, AiContentGuard.Suggestion.LOG_WEIGHT);
        assertTrue(rendered.contains("完成率暂无（无未取消计划）"));
        assertTrue(rendered.contains("暂无足够记录，无法计算已记录摄入均值"));
        assertTrue(rendered.contains("变化 暂无（仅 1 天记录）"));
        assertTrue(rendered.contains("最近 7 天无体重记录，暂无均值"));
        assertFalse(rendered.contains("能量 0"));
        assertTrue(AiContentGuard.eligibleIds(partial).contains("LOG_WEIGHT"));
    }
}
