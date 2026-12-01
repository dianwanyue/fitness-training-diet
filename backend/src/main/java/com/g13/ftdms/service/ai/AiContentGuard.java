package com.g13.ftdms.service.ai;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;

/** 模型只选择建议 ID；不接纳任何自由文字或模型提供的统计值。 */
public final class AiContentGuard {
    private static final int MAX_SELECTION_CHARS = 256;
    // 旧版正文一律经过 String.trim()；不可能以此控制字符开头。
    private static final String STORAGE_PREFIX = "\u001fFTDMS:ADVICE:1:";

    private AiContentGuard() {
    }

    public enum Suggestion {
        LOG_MEALS("可以优先补齐餐次和份量记录；只根据已记录的餐食核对，不把漏记当作零摄入。"),
        LOG_TRAINING("可以在训练结束后记录动作、组数与次数，方便区分实际训练和原定计划。"),
        LOG_WEIGHT("如希望观察体重趋势，可在相近条件下记录体重，积累更多可比较的记录。"),
        REVIEW_PLANS("可以回顾未完成或取消的计划，按可用时间安排便于记录和执行的训练。"),
        KEEP_LOGGING("可以继续记录训练、饮食和体重，之后按同一统计口径对比近期记录。");

        private final String text;

        Suggestion(String text) {
            this.text = text;
        }

        String text() {
            return text;
        }

        private boolean appliesTo(AiSummary summary) {
            return switch (this) {
                case LOG_MEALS -> summary.intake().validDays() < summary.periodDays();
                case LOG_TRAINING -> summary.training().workoutCount() == 0;
                case LOG_WEIGHT -> summary.weight().validDays() < 3 || summary.weight().sevenDayAvg() == null;
                case REVIEW_PLANS -> summary.training().completedCount() < summary.training().plannedCount();
                case KEEP_LOGGING -> true;
            };
        }
    }

    public static List<String> eligibleIds(AiSummary summary) {
        return Arrays.stream(Suggestion.values()).filter(s -> s.appliesTo(summary)).map(Suggestion::name).toList();
    }

    public static Suggestion parseSelection(String raw, List<String> allowedIds, ObjectMapper mapper) {
        if (raw == null || raw.isBlank() || raw.length() > MAX_SELECTION_CHARS) {
            throw new AiModelException("模型未返回有效建议 JSON");
        }
        JsonNode result;
        try {
            result = mapper.reader()
                    .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(raw);
        } catch (IOException ex) {
            // 错误和日志中不保留任意模型文字。
            throw new AiModelException("模型建议不是唯一的 JSON 对象");
        }
        JsonNode id = result == null ? null : result.get("suggestionId");
        if (result == null || !result.isObject() || result.size() != 1 || id == null || !id.isTextual()
                || !allowedIds.contains(id.textValue())) {
            throw new AiModelException("模型建议不在本次允许范围或字段不符");
        }
        return Suggestion.valueOf(id.textValue());
    }

    public static String storageValue(Suggestion selected) {
        return STORAGE_PREFIX + selected.name();
    }

    public static Suggestion storedSelection(String content, AiSummary summary) {
        if (content == null || !content.startsWith(STORAGE_PREFIX)) {
            return null;
        }
        String id = content.substring(STORAGE_PREFIX.length());
        return eligibleIds(summary).contains(id) ? Suggestion.valueOf(id) : null;
    }
}
