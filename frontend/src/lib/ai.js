import { dateRange, summarize } from "./domain.js";

/** 五段式正文的固定小标题，与后端系统提示、详细设计 F 模块一致 */
export const REPORT_SECTIONS = ["数据概况", "训练执行", "营养摄入", "体重趋势", "可采取的调整"];

/** 授权范围说明：首版只有一种范围 */
export const CONSENT_SCOPE = "BODY_DIET_TRAINING_30D";
export const CONSENT_SCOPE_LABEL = "身体数据 · 饮食 · 训练记录（最近 30 天）";
export const FACTS_NOTICE = "事实段落由服务端按记录统计生成；本地模型只从预设的非医疗建议中选择一项调整重点。";
export const RECORDED_INTAKE_NOTICE = "日均已记录摄入仅按有饮食记录的日期计算，不代表全天实际摄入；没有记录的日期不按零计算。";

/**
 * 把报告正文拆成五段。
 * 模型偶发不按格式输出时，整段作为「分析正文」返回，不丢内容。
 * @param {string} content 报告正文
 * @returns {{title: string, body: string}[]}
 */
export function parseReportSections(content) {
  const text = typeof content === "string" ? content.trim() : "";
  if (!text) return [];
  const parts = text.split(/(?=【[^】]{2,12}】)/).map((part) => part.trim()).filter(Boolean);
  const sections = parts.map((part) => {
    const match = part.match(/^【([^】]{2,12})】\s*([\s\S]*)$/);
    return match ? { title: match[1], body: match[2].trim() } : { title: "分析正文", body: part };
  });
  return sections.length ? sections : [{ title: "分析正文", body: text }];
}

/** DEGRADED/LOCAL reports expose only their saved statistics, not arbitrary text. */
export function reportSections(report) {
  return report?.status === "SUCCESS" ? parseReportSections(report.content) : [];
}

/**
 * 状态文案。
 * SUCCESS 正常；DEGRADED 模型不可用仅保留统计值；LOCAL 为本地演示，不调用模型。
 */
export function statusLabel(status) {
  return { SUCCESS: "已生成", DEGRADED: "仅统计值", LOCAL: "本地演示" }[status] || "未知状态";
}

/** 状态对应的样式类，供模板区分颜色 */
export function statusTone(status) {
  return status === "SUCCESS" ? "badge" : "badge warm";
}

/**
 * 后端时间形如 2026-11-22T18:05:00 或 2026-11-22 18:05:00，统一显示为 11-22 18:05。
 * 无法识别时原样返回，不猜测时区。
 */
export function formatDateTime(value) {
  const match = typeof value === "string" && value.match(/^(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2})/);
  return match ? `${match[2]}-${match[3]} ${match[4]}:${match[5]}` : (value || "—");
}

/** 百分比：后端 completionRate 为 0–1 的小数，空值不显示为 0 */
export function percent(value) {
  if (value == null || value === "") return "—";
  const number = Number(value);
  return Number.isFinite(number) ? `${Math.round(number * 100)}%` : "—";
}

/** 数值保留 1 位小数；null 保持「—」，不补零 */
export function decimal(value, digits = 1) {
  if (value == null || value === "") return "—";
  const number = Number(value);
  return Number.isFinite(number) ? number.toFixed(digits) : "—";
}

/**
 * 从 DS15 摘要中提取页面要展示的核对指标。
 * 这些值来自后端统计，与模型正文分开呈现，便于核对。
 * @param {object|null} summary 摘要 JSON
 * @returns {{label: string, value: string, unit: string}[]}
 */
export function summaryMetrics(summary) {
  if (!summary) return [];
  const training = summary.training || {};
  const intake = summary.intake || {};
  const weight = summary.weight || {};
  return [
    { label: "有效记录", value: decimal(summary.validDays, 0), unit: "天" },
    { label: "计划完成率", value: percent(training.completionRate), unit: "" },
    { label: "实际训练", value: decimal(training.workoutCount, 0), unit: "次" },
    { label: "日均已记录摄入", value: decimal(intake.avgKcal, 0), unit: "kcal" },
    { label: "体重变化", value: weight.change == null || (weight.validDays != null && weight.validDays < 2) ? "—" : `${Number(weight.change) > 0 ? "+" : ""}${decimal(weight.change)}`, unit: "kg" },
    { label: "近七日体重均值", value: decimal(weight.sevenDayAvg), unit: "kg" },
  ];
}

/** 本地演示的统计口径说明，与真实后端 DEGRADED 提示同义但明确“未调用模型” */
export const DEMO_NOTICE =
  "本地演示模式不调用模型，仅展示按 F1–F3 口径算出的统计值；切换到「真实后端模式」可生成解释文本。";

/**
 * 本地演示报告：只用演示数据算统计值，不编造任何分析结论。
 * @param {object} data 演示数据仓库（plans/workouts/diet/body）
 * @param {number} periodDays 7 或 30
 * @param {string} end 结束日期（业务日期）
 */
export function buildDemoReport(data, periodDays, end) {
  const start = dateRange(end, periodDays)[0];
  const result = summarize(data, start, end);
  const dates = new Set();
  for (const record of data?.diet ?? []) {
    if (record.date >= start && record.date <= end) dates.add(record.date);
  }
  for (const record of data?.body ?? []) {
    if (record.date >= start && record.date <= end) dates.add(record.date);
  }
  for (const record of data?.workouts ?? []) {
    if (record.date >= start && record.date <= end) dates.add(record.date);
  }
  const weights = result.weights.filter((value) => value != null);
  const first = weights.length ? weights[0] : null;
  const last = weights.length ? weights[weights.length - 1] : null;
  const within = (record) => record.date >= start && record.date <= end;
  const plans = (data?.plans ?? []).filter(within);
  const cancelledCount = plans.filter((plan) => plan.status === "cancelled").length;
  const completedCount = plans.filter((plan) => plan.status === "completed").length;
  const denominator = plans.length - cancelledCount;
  return {
    id: `local-${periodDays}-${end}`,
    periodStart: start,
    periodEnd: end,
    periodDays,
    status: "LOCAL",
    content: "",
    modelName: "未调用模型",
    modelVersion: "local",
    validDays: dates.size,
    createdAt: `${end} 00:00:00`,
    notice: DEMO_NOTICE,
    summaryJson: {
      periodDays,
      periodStart: start,
      periodEnd: end,
      validDays: dates.size,
      training: {
        plannedCount: plans.length,
        completedCount,
        cancelledCount,
        completionRate: denominator ? completedCount / denominator : null,
        workoutCount: (data?.workouts ?? []).filter(within).length,
        extraWorkoutCount: result.temporaryWorkouts,
      },
      intake: { validDays: result.dietDays, avgKcal: null },
      weight: {
        validDays: result.weightDays,
        first,
        last,
        change: first != null && last != null ? Number((last - first).toFixed(2)) : null,
        sevenDayAvg: result.weightAverage,
      },
    },
  };
}
