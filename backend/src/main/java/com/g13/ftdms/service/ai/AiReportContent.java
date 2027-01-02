package com.g13.ftdms.service.ai;

import java.math.BigDecimal;
import java.time.LocalDate;

/** 从同一份 DS15 快照确定性地渲染事实；第五段只使用预审过的建议与推荐模板。 */
public final class AiReportContent {
    private AiReportContent() {
    }

    public static String render(AiSummary summary, AiContentGuard.Selection selection) {
        return render(summary, selection.suggestion(), selection.video(), selection.diet(), selection.plan());
    }

    public static String render(AiSummary summary, AiContentGuard.Suggestion suggestion) {
        return render(summary, new AiContentGuard.Selection(suggestion,
                AiContentGuard.VideoAdvice.VIDEO_STRENGTH_FORM, AiContentGuard.DietAdvice.DIET_PORTION_REGULAR,
                AiContentGuard.PlanAdvice.PLAN_RECOVERY_CONSISTENCY));
    }

    public static String render(AiSummary summary, AiContentGuard.Suggestion suggestion,
                                AiContentGuard.VideoAdvice video, AiContentGuard.DietAdvice diet,
                                AiContentGuard.PlanAdvice plan) {
        AiSummary.Training training = summary.training();
        String completion = training.completionRate() == null ? "完成率暂无（无未取消计划）"
                : "完成率 " + number(training.completionRate().movePointRight(2)) + "%（已完成计划数 ÷ 未取消计划数）";
        return String.join("\n\n",
                "【数据概况】统计区间：%s 至 %s（含首尾，共 %d 天）；有效记录 %d 天（饮食、实际训练或体重有记录的日期去重）。"
                        .formatted(summary.periodStart(), summary.periodEnd(), summary.periodDays(), summary.validDays()),
                "【训练执行】计划 %d 项，完成 %d 项，取消 %d 项；%s。实际训练 %d 次，其中临时训练 %d 次。"
                        .formatted(training.plannedCount(), training.completedCount(), training.cancelledCount(),
                                completion, training.workoutCount(), training.extraWorkoutCount()),
                "【营养摄入】" + intake(summary),
                "【体重趋势】" + weight(summary),
                "【可采取的调整】" + suggestion.text()
                        + "\n健身视频推荐：" + video.title() + "——" + video.text()
                        + "\n饮食推荐：" + diet.text()
                        + "\n健身计划推荐：" + plan.text());
    }

    private static String intake(AiSummary summary) {
        AiSummary.Intake intake = summary.intake();
        String coverage = "饮食有记录 %d 天（区间共 %d 天）；".formatted(intake.validDays(), summary.periodDays());
        String averages = intake.validDays() == 0 ? "暂无足够记录，无法计算已记录摄入均值。"
                : "仅按有记录日计算已记录摄入均值：能量 %s，蛋白质 %s，碳水 %s，脂肪 %s。"
                        .formatted(quantity(intake.avgKcal(), "千卡"), quantity(intake.avgProteinG(), "克"),
                                quantity(intake.avgCarbG(), "克"), quantity(intake.avgFatG(), "克"));
        return coverage + averages + "缺失日期不补零，已记录摄入不代表全天实际摄入。";
    }

    private static String weight(AiSummary summary) {
        AiSummary.Weight weight = summary.weight();
        if (weight.validDays() == 0) {
            return "体重有记录 0 天；暂无足够记录，无法判断体重变化。";
        }
        String period = "体重有记录 %d 天；区间首值 %s，末值 %s，变化 %s。"
                .formatted(weight.validDays(), quantity(weight.first(), "千克"), quantity(weight.last(), "千克"),
                        weight.validDays() > 1 ? quantity(weight.change(), "千克") : "暂无（仅 1 天记录）");
        LocalDate recentStart = summary.periodEnd().minusDays(6);
        if (recentStart.isBefore(summary.periodStart())) {
            recentStart = summary.periodStart();
        }
        return period + (weight.sevenDayAvg() == null ? "最近 7 天无体重记录，暂无均值。"
                : "最近 7 天（%s 至 %s）有记录日平均 %s。"
                        .formatted(recentStart, summary.periodEnd(), quantity(weight.sevenDayAvg(), "千克")));
    }

    private static String quantity(BigDecimal value, String unit) {
        return value == null ? "暂无" : number(value) + " " + unit;
    }

    private static String number(BigDecimal value) {
        return value.stripTrailingZeros().toPlainString();
    }
}
