package com.g13.ftdms.service.ai;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;

/**
 * 模型输出守卫：模型只从服务端给出的预设枚举中选择建议与推荐，不接纳任何自由文字或模型提供的统计值。
 *
 * <p>模型返回的 JSON 必须且只能包含四个字段：
 * {@code suggestionId}（总体调整建议）、{@code videoId}（健身视频推荐）、
 * {@code dietId}（饮食推荐）、{@code planId}（健身计划推荐）。四个值都必须落在本次允许的枚举内，
 * 否则整份输出判为非法并由上层按 DEGRADED 降级。落库只保存这份选择标记，正文始终由服务端确定性渲染。</p>
 */
public final class AiContentGuard {
    private static final int MAX_SELECTION_CHARS = 512;
    // 旧版正文一律经过 String.trim()；不可能以此控制字符开头。
    private static final String STORAGE_PREFIX_V1 = "\u001fFTDMS:ADVICE:1:";
    private static final String STORAGE_PREFIX_V2 = "\u001fFTDMS:ADVICE:2:";

    private AiContentGuard() {
    }

    /** 总体调整建议（依据记录完整度与计划执行情况给出） */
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

        public String text() {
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

    /** 健身视频推荐（提供可检索的教学主题，不提供可能失效的外部链接） */
    public enum VideoAdvice {
        VIDEO_STRENGTH_FORM("新手全身力量动作教学",
                "在视频平台搜索「新手 全身力量训练 标准动作 教学」，重点观看深蹲、俯卧撑、划船、硬拉与肩推的动作讲解，先用轻重量或自重熟悉轨迹。"),
        VIDEO_CARDIO_BEGINNER("低冲击有氧入门",
                "搜索「新手 低冲击有氧 快走 椭圆机 教学」，跟随 20–30 分钟中等强度课程；关节不适时改用快走，循序渐进增加时长。"),
        VIDEO_CORE_STRETCH("核心稳定与训练后拉伸",
                "搜索「核心稳定训练 训练后拉伸 教学」，每次训练后安排 5–10 分钟静态拉伸与呼吸放松，帮助恢复。"),
        VIDEO_HOME_NO_EQUIPMENT("居家无器械入门",
                "搜索「居家 无器械 全身训练 入门」，选择 15–20 分钟、以自重动作和低冲击有氧为主的课程，适合没有器械或时间紧张时练习。");

        private final String title;
        private final String text;

        VideoAdvice(String title, String text) {
            this.title = title;
            this.text = text;
        }

        public String title() {
            return title;
        }

        public String text() {
            return text;
        }
    }

    /** 饮食推荐（一般性非医疗建议） */
    public enum DietAdvice {
        DIET_PROTEIN_EACH_MEAL("每餐安排一掌心优质蛋白（鸡胸肉、鱼、鸡蛋、牛奶或豆制品），训练后 1–2 小时内补充蛋白质与适量主食。"),
        DIET_VEGETABLE_WHOLE_GRAIN("每餐一半蔬菜、优先全谷物和薯类主食，减少含糖饮料与油炸食品。"),
        DIET_PORTION_REGULAR("规律三餐、控制份量与进食速度；如需减脂，每日热量缺口建议控制在 300–500 kcal，不要过度节食。"),
        DIET_HYDRATION_SODIUM("保证饮水，训练日适当补充水分与电解质；饮食清淡，少盐少加工食品。"),
        DIET_RECORD_COMPLETENESS("先完整记录 3–7 天饮食再评估；按实际克重记录，调味品与饮料也要计入。");

        private final String text;

        DietAdvice(String text) {
            this.text = text;
        }

        public String text() {
            return text;
        }
    }

    /** 健身计划推荐（一般性训练安排建议） */
    public enum PlanAdvice {
        PLAN_MUSCLE_GAIN_3D("增肌方向：每周 3 次全身力量训练（隔天进行），每个动作 2–3 组 × 8–12 次，逐步增加重量；每周同一肌群累计约 10 组。"),
        PLAN_FAT_LOSS_COMBO("减脂方向：每周 2–3 次全身抗阻以保留肌肉，同时每周累计 150–300 分钟中等强度有氧；体重下降过快时适当增加主食。"),
        PLAN_GENERAL_ACTIVE("增强体质方向：每周 3 次全身基础训练，另保持每天快走 20–30 分钟，逐步达到每周 150 分钟中等强度活动。"),
        PLAN_RECOVERY_CONSISTENCY("先保证每周 2 次训练并能坚持 4 周，再逐步加量；同一肌群训练间隔至少 48 小时，保证睡眠与恢复。");

        private final String text;

        PlanAdvice(String text) {
            this.text = text;
        }

        public String text() {
            return text;
        }
    }

    /** 本次允许的四类枚举值 */
    public record Allowed(List<String> suggestions, List<String> videos, List<String> diets, List<String> plans) {
    }

    /** 模型选择结果 */
    public record Selection(Suggestion suggestion, VideoAdvice video, DietAdvice diet, PlanAdvice plan) {
    }

    /** 按统计摘要筛选总体建议，其余三类推荐全部开放给模型按当前情况选择 */
    public static Allowed allowed(AiSummary summary) {
        List<String> suggestions = Arrays.stream(Suggestion.values())
                .filter(s -> s.appliesTo(summary)).map(Enum::name).toList();
        return new Allowed(suggestions,
                Arrays.stream(VideoAdvice.values()).map(Enum::name).toList(),
                Arrays.stream(DietAdvice.values()).map(Enum::name).toList(),
                Arrays.stream(PlanAdvice.values()).map(Enum::name).toList());
    }

    /** 兼容旧调用：仅返回总体建议的允许值 */
    public static List<String> eligibleIds(AiSummary summary) {
        return allowed(summary).suggestions();
    }

    /**
     * 严格解析模型输出：唯一 JSON 对象，恰好包含四个允许字段，值均在对应枚举内。
     *
     * @param raw     模型返回的原始文本
     * @param allowed 本次允许的枚举
     * @param mapper  JSON 解析器
     * @return 已校验的四项选择
     * @throws AiModelException 输出非 JSON、缺字段、多字段、重复键、尾随内容或取值不在允许范围
     */
    public static Selection parseSelection(String raw, Allowed allowed, ObjectMapper mapper) {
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
        if (result == null || !result.isObject() || result.size() != 4) {
            throw new AiModelException("模型建议必须恰好包含四个选择字段");
        }
        String suggestion = requireText(result, "suggestionId", allowed.suggestions());
        String video = requireText(result, "videoId", allowed.videos());
        String diet = requireText(result, "dietId", allowed.diets());
        String plan = requireText(result, "planId", allowed.plans());
        try {
            return new Selection(Suggestion.valueOf(suggestion), VideoAdvice.valueOf(video),
                    DietAdvice.valueOf(diet), PlanAdvice.valueOf(plan));
        } catch (IllegalArgumentException ex) {
            throw new AiModelException("模型建议不在本次允许范围");
        }
    }

    private static String requireText(JsonNode object, String field, List<String> allowed) {
        JsonNode node = object.get(field);
        if (node == null || !node.isTextual() || !allowed.contains(node.textValue())) {
            throw new AiModelException("模型建议字段不符：" + field);
        }
        return node.textValue();
    }

    /** 落库标记：只保存四项枚举名，不保存任何模型自由文字 */
    public static String storageValue(Selection selected) {
        return STORAGE_PREFIX_V2 + selected.suggestion().name() + ":" + selected.video().name()
                + ":" + selected.diet().name() + ":" + selected.plan().name();
    }

    /** 旧版单建议落库标记（仅用于兼容已存在的历史报告） */
    public static String legacyStorageValue(Suggestion selected) {
        return STORAGE_PREFIX_V1 + selected.name();
    }

    /**
     * 读取并校验落库标记。
     *
     * <p>当前版本（v2）要求四项枚举均合法且总体建议仍适用于该摘要；旧版（v1）只保存了总体建议，
     * 若总体建议仍适用则以默认三类推荐渲染，保证升级前生成的报告可继续查看。</p>
     */
    public static Selection storedSelection(String content, AiSummary summary) {
        if (content == null) {
            return null;
        }
        if (content.startsWith(STORAGE_PREFIX_V2)) {
            String body = content.substring(STORAGE_PREFIX_V2.length());
            String[] parts = body.split(":", -1);
            if (parts.length != 4) {
                return null;
            }
            List<String> allowedSuggestions = eligibleIds(summary);
            if (!allowedSuggestions.contains(parts[0])) {
                return null;
            }
            try {
                return new Selection(Suggestion.valueOf(parts[0]), VideoAdvice.valueOf(parts[1]),
                        DietAdvice.valueOf(parts[2]), PlanAdvice.valueOf(parts[3]));
            } catch (IllegalArgumentException ex) {
                return null;
            }
        }
        if (content.startsWith(STORAGE_PREFIX_V1)) {
            String id = content.substring(STORAGE_PREFIX_V1.length());
            if (!eligibleIds(summary).contains(id)) {
                return null;
            }
            try {
                return new Selection(Suggestion.valueOf(id), VideoAdvice.VIDEO_STRENGTH_FORM,
                        DietAdvice.DIET_PORTION_REGULAR, PlanAdvice.PLAN_RECOVERY_CONSISTENCY);
            } catch (IllegalArgumentException ex) {
                return null;
            }
        }
        return null;
    }
}
