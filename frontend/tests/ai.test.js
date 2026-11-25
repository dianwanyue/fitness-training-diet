import test from "node:test";
import assert from "node:assert/strict";
import { createApi } from "../src/lib/http.js";
import { createRemoteRepository } from "../src/lib/remoteRepository.js";
import {
  DEMO_NOTICE,
  FACTS_NOTICE,
  RECORDED_INTAKE_NOTICE,
  buildDemoReport,
  formatDateTime,
  parseReportSections,
  reportSections,
  percent,
  statusLabel,
  statusTone,
  summaryMetrics,
} from "../src/lib/ai.js";

class MemoryStorage {
  entries = new Map();
  getItem(key) { return this.entries.get(key) ?? null; }
  setItem(key, value) { this.entries.set(key, String(value)); }
  removeItem(key) { this.entries.delete(key); }
}
const SESSION = "ftdms.remote.v1.session";

function fixture(handler) {
  const storage = new MemoryStorage(), calls = [];
  storage.setItem(SESSION, JSON.stringify({ token: "token-A", expiresAt: Date.now() + 3600000,
    user: { id: 1, username: "alice", role: "USER" } }));
  const client = { async request(config) { calls.push(structuredClone(config)); return handler(config); } };
  return { repository: createRemoteRepository({ storage, client }), calls };
}

const CONTENT = [
  "【数据概况】过去 7 天有效记录 4 天。",
  "【训练执行】计划 2 个，完成 1 个。",
  "【营养摄入】日均摄入 1800 kcal。",
  "【体重趋势】体重下降 0.6 kg。",
  "【可采取的调整】保持记录。",
].join("\n");

test("五段正文按小标题拆分，缺标题时整段保留", () => {
  const sections = parseReportSections(CONTENT);
  assert.equal(sections.length, 5);
  assert.equal(sections[0].title, "数据概况");
  assert.match(sections[0].body, /有效记录 4 天/);
  assert.equal(sections[4].title, "可采取的调整");

  const plain = parseReportSections("模型只返回了一段话。");
  assert.deepEqual(plain, [{ title: "分析正文", body: "模型只返回了一段话。" }]);
  assert.deepEqual(parseReportSections(""), []);
  assert.deepEqual(parseReportSections(null), []);
});

test("历史降级报告只展示统计摘要，忽略旧自由正文", () => {
  const summaryJson = { validDays: 4, intake: { avgKcal: 133 } };
  const report = { status: "DEGRADED", content: CONTENT, summaryJson };
  assert.deepEqual(reportSections(report), []);
  assert.equal(reportSections({ ...report, status: "SUCCESS" }).length, 5);
  assert.equal(summaryMetrics(report.summaryJson).find((metric) => metric.label === "日均已记录摄入").value, "133");
});

test("状态与时间的展示文案不猜测未知值", () => {
  assert.equal(statusLabel("SUCCESS"), "已生成");
  assert.equal(statusLabel("DEGRADED"), "仅统计值");
  assert.equal(statusLabel("LOCAL"), "本地演示");
  assert.equal(statusLabel(null), "未知状态");
  assert.equal(statusTone("SUCCESS"), "badge");
  assert.match(statusTone("DEGRADED"), /warm/);

  assert.equal(formatDateTime("2026-11-22T18:05:09"), "11-22 18:05");
  assert.equal(formatDateTime("2026-11-22 08:00:00"), "11-22 08:00");
  assert.equal(formatDateTime(""), "—");
  assert.equal(formatDateTime("昨天"), "昨天");
});

test("百分比与空值：不把「没有记录」显示成 0", () => {
  assert.equal(percent("0.666666"), "67%");
  assert.equal(percent(1), "100%");
  assert.equal(percent(0), "0%");
  assert.equal(percent(null), "—");
  assert.equal(percent(""), "—");
});

test("统计值核对表来自摘要，缺项显示破折号", () => {
  const metrics = summaryMetrics({
    validDays: 4,
    training: { completionRate: "0.5", workoutCount: 2 },
    intake: { avgKcal: "1830.40" },
    weight: { change: -0.6, sevenDayAvg: "70.25" },
  });
  const byLabel = Object.fromEntries(metrics.map((item) => [item.label, item]));
  assert.equal(byLabel["有效记录"].value, "4");
  assert.equal(byLabel["计划完成率"].value, "50%");
  assert.equal(byLabel["日均已记录摄入"].value, "1830");
  assert.equal(byLabel["体重变化"].value, "-0.6");
  assert.equal(byLabel["近七日体重均值"].value, "70.3");
  assert.deepEqual(summaryMetrics(null), []);

  const sparse = summaryMetrics({ validDays: 3 });
  assert.equal(sparse.find((item) => item.label === "计划完成率").value, "—");
  assert.equal(sparse.find((item) => item.label === "体重变化").value, "—");
  // 同一个记录点作首末相减会得到 0，不等于观察到了体重无变化。
  const oneWeight = summaryMetrics({ validDays: 3, weight: { validDays: 1, change: 0, sevenDayAvg: 70 } });
  assert.equal(oneWeight.find((item) => item.label === "体重变化").value, "—");
  const unchanged = summaryMetrics({ validDays: 3, weight: { validDays: 2, change: 0 } });
  assert.equal(unchanged.find((item) => item.label === "体重变化").value, "0.0");
});

test("本地演示报告只算统计值，不生成任何分析正文", () => {
  const data = {
    plans: [
      { date: "2026-11-19", status: "completed" },
      { date: "2026-11-20", status: "cancelled" },
    ],
    workouts: [{ date: "2026-11-21", planId: null }],
    body: [
      { date: "2026-11-16", weight: 70 },
      { date: "2026-11-17", weight: 70.5 },
      { date: "2026-11-18", weight: 71 },
    ],
    diet: [],
  };
  const report = buildDemoReport(data, 7, "2026-11-22");
  assert.equal(report.periodStart, "2026-11-16");
  assert.equal(report.periodEnd, "2026-11-22");
  assert.equal(report.status, "LOCAL");
  assert.equal(report.content, "");
  assert.equal(report.notice, DEMO_NOTICE);
  // 有效日 = 饮食 ∪ 训练 ∪ 体重 = 16、17、18、21
  assert.equal(report.validDays, 4);
  assert.equal(report.summaryJson.training.plannedCount, 2);
  assert.equal(report.summaryJson.training.cancelledCount, 1);
  assert.equal(report.summaryJson.training.completionRate, 1);
  assert.equal(report.summaryJson.training.workoutCount, 1);
  assert.equal(report.summaryJson.weight.change, 1);
  const sections = parseReportSections(report.content);
  assert.deepEqual(sections, []);
});

test("远端仓储按接口文档调用 G 族：路径、方法、请求体与鉴权头", async () => {
  const handlers = {
    "GET /ai/consent": () => ({ granted: false, scope: "BODY_DIET_TRAINING_30D", grantedAt: null }),
    "POST /ai/consent": () => ({ granted: true, scope: "BODY_DIET_TRAINING_30D", grantedAt: "2026-11-22 18:00:00" }),
    "DELETE /ai/consent": () => ({ granted: false, revokedAt: "2026-11-22 18:10:00" }),
    "POST /ai/reports": () => ({ id: 9, status: "SUCCESS", content: CONTENT }),
    "GET /ai/reports": () => ({ list: [], page: 1, size: 7, total: 0 }),
    "GET /ai/reports/9": () => ({ id: 9, summaryJson: { validDays: 4 } }),
    "DELETE /ai/reports/9": () => null,
  };
  const { repository, calls } = fixture((config) => {
    const key = `${config.method} ${config.url}`;
    if (!handlers[key]) throw new Error(`Unexpected request ${key}`);
    return handlers[key]();
  });

  assert.equal((await repository.aiConsent()).granted, false);
  assert.equal((await repository.grantAiConsent("BODY_DIET_TRAINING_30D")).granted, true);
  assert.equal((await repository.revokeAiConsent()).granted, false);
  assert.equal((await repository.generateAiReport(7)).id, 9);
  assert.equal((await repository.listAiReports(2, 7)).total, 0);
  assert.equal((await repository.getAiReport(9)).summaryJson.validDays, 4);
  assert.equal(await repository.deleteAiReport(9), null);

  assert.deepEqual(calls.map((call) => `${call.method} ${call.url}`), [
    "GET /ai/consent",
    "POST /ai/consent",
    "DELETE /ai/consent",
    "POST /ai/reports",
    "GET /ai/reports",
    "GET /ai/reports/9",
    "DELETE /ai/reports/9",
  ]);
  assert.deepEqual(calls[1].data, { scope: "BODY_DIET_TRAINING_30D" });
  assert.deepEqual(calls[3].data, { periodDays: 7 });
  assert.deepEqual(calls[4].params, { page: 2, size: 7 });
  for (const call of calls) assert.equal(call.headers.Authorization, "Bearer token-A");
});

test("只给 POST /ai/reports 85 秒，Axios 合并后的 G1–G3、G5–G7 和其他请求仍为 15 秒", async () => {
  const storage = new MemoryStorage();
  storage.setItem(SESSION, JSON.stringify({ token: "fake", expiresAt: Date.now() + 60000, user: { username: "fixture" } }));
  const client = createApi("/api/v1"), requests = [];
  client.defaults.adapter = async (config) => {
    requests.push([config.method.toUpperCase(), config.url, config.timeout]);
    return { status: 200, headers: {}, config, data: { code: 0, data: null } };
  };
  const repository = createRemoteRepository({ storage, client });
  await repository.aiConsent();
  await repository.grantAiConsent("BODY_DIET_TRAINING_30D");
  await repository.revokeAiConsent();
  await repository.generateAiReport(7);
  await repository.listAiReports(1, 7);
  await repository.getAiReport(9);
  await repository.deleteAiReport(9);
  await repository.saveBody({ date: "2026-11-22", weight: 70 });
  assert.equal(client.defaults.timeout, 15_000);
  assert.deepEqual(requests, [
    ["GET", "/ai/consent", 15_000], ["POST", "/ai/consent", 15_000], ["DELETE", "/ai/consent", 15_000],
    ["POST", "/ai/reports", 85_000], ["GET", "/ai/reports", 15_000],
    ["GET", "/ai/reports/9", 15_000], ["DELETE", "/ai/reports/9", 15_000], ["PUT", "/body-records", 15_000],
  ]);
});

test("AI 页面说明把服务端事实、允许的建议和记录摄入与全天总量区分开", () => {
  assert.match(FACTS_NOTICE, /事实段落由服务端按记录统计生成/);
  assert.match(FACTS_NOTICE, /模型只从预设的非医疗建议中选择/);
  assert.match(RECORDED_INTAKE_NOTICE, /仅按有饮食记录的日期计算/);
  assert.match(RECORDED_INTAKE_NOTICE, /不代表全天实际摄入/);
});
