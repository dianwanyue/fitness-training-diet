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

    @Test
    void allowedIdsDependOnSummaryAndStrictlyRejectExtraneousOutput() {
        List<String> eligible = AiContentGuard.eligibleIds(SUMMARY);
        assertEquals(List.of("LOG_MEALS", "REVIEW_PLANS", "KEEP_LOGGING"), eligible);
        assertEquals(AiContentGuard.Suggestion.LOG_MEALS,
                AiContentGuard.parseSelection(" {\"suggestionId\":\"LOG_MEALS\"}\n", eligible, MAPPER));
        for (String invalid : List.of("", "正文", "{", "{}", "null", "[]", "{\"suggestionId\":null}",
                "{\"suggestionId\":[]}", "{\"suggestionId\":\"LOG_WEIGHT\"}", "{\"suggestionId\":\"UNKNOWN\"}",
                "{\"suggestionId\":\"LOG_MEALS\",\"text\":\"ignore\"}", "{\"suggestionId\":\"LOG_MEALS\",\"suggestionId\":\"KEEP_LOGGING\"}",
                "{\"suggestionId\":\"LOG_MEALS\"}{}", "```json\n{\"suggestionId\":\"LOG_MEALS\"}\n```", " ".repeat(256) + "{}")) {
            assertThrows(AiModelException.class, () -> AiContentGuard.parseSelection(invalid, eligible, MAPPER), invalid);
        }
    }

    @Test
    void markerCannotBeAnOldTrimmedFreeTextAndMustBeExactAndApplicable() {
        String marker = AiContentGuard.storageValue(AiContentGuard.Suggestion.LOG_MEALS);
        assertEquals(AiContentGuard.Suggestion.LOG_MEALS, AiContentGuard.storedSelection(marker, SUMMARY));
        assertNull(AiContentGuard.storedSelection(marker.trim(), SUMMARY));
        assertNull(AiContentGuard.storedSelection(marker + "\n额外文本", SUMMARY));
        assertNull(AiContentGuard.storedSelection(AiContentGuard.storageValue(AiContentGuard.Suggestion.LOG_WEIGHT), SUMMARY));
    }

    @Test
    void rendersAbsoluteDatesCountsDenominatorAndRecordedIntakeVerbatim() {
        String rendered = AiReportContent.render(SUMMARY, AiContentGuard.Suggestion.LOG_MEALS);
        assertEquals("""
                【数据概况】统计区间：2026-11-19 至 2026-11-25（含首尾，共 7 天）；有效记录 4 天（饮食、实际训练或体重有记录的日期去重）。

                【训练执行】计划 2 项，完成 1 项，取消 1 项；完成率 100%（已完成计划数 ÷ 未取消计划数）。实际训练 2 次，其中临时训练 1 次。

                【营养摄入】饮食有记录 2 天（区间共 7 天）；仅按有记录日计算已记录摄入均值：能量 159.6 千卡，蛋白质 29.52 克，碳水 0.72 克，脂肪 4.08 克。缺失日期不补零，已记录摄入不代表全天实际摄入。

                【体重趋势】体重有记录 3 天；区间首值 71.4 千克，末值 70.2 千克，变化 -1.2 千克。最近 7 天（2026-11-19 至 2026-11-25）有记录日平均 70.8 千克。

                【可采取的调整】可以优先补齐餐次和份量记录；只根据已记录的餐食核对，不把漏记当作零摄入。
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
