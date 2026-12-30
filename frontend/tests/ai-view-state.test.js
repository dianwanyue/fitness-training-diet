import test from "node:test";
import assert from "node:assert/strict";
import { effectScope, nextTick, ref } from "vue";
import { useAiViewState } from "../src/lib/aiViewState.js";
import { apiError } from "../src/lib/http.js";

function deferred() {
  let resolve, reject;
  const promise = new Promise((yes, no) => { resolve = yes; reject = no; });
  return { promise, resolve, reject };
}
const oldReport = { id: 9, periodDays: 30, status: "DEGRADED", content: "", summaryJson: { validDays: 4 } };
const created = { id: 10, periodDays: 7, status: "SUCCESS", content: "【数据概况】采用服务端统计。" };

function fixture(t, overrides = {}) {
  const calls = [];
  const store = {
    data: ref({}), user: ref({ username: "fixture" }), mode: ref("remote"), aiPendingPeriod: ref(null),
    aiConsent: async () => ({ granted: true }), grantAiConsent: async () => ({ granted: true }),
    revokeAiConsent: async () => ({ granted: false }), deleteAiReport: async () => null,
    aiSettings: async () => ({ mode: "LOCAL", apiConfigured: true, localModel: "qwen3:test",
      localModelName: "Qwen3 Test", apiModel: "qwen-plus", apiModelName: "Qwen Plus" }),
    switchAiMode: async (mode) => ({ mode: String(mode).toUpperCase(), apiConfigured: true,
      localModel: "qwen3:test", localModelName: "Qwen3 Test", apiModel: "qwen-plus", apiModelName: "Qwen Plus" }),
    generateAiReport: async (days) => { calls.push(["generate", days]); return created; },
    listAiReports: async (page) => { calls.push(["history", page]); return { list: [oldReport], page, total: 12 }; },
    getAiReport: async (id) => { calls.push(["open", id]); return id === oldReport.id ? oldReport : { ...created, summaryJson: { validDays: 3 } }; },
    ...overrides,
  };
  const scope = effectScope();
  t.after(() => scope.stop());
  // Let each fixture install a deferred method before setup captures its dependencies.
  return { mount: () => scope.run(() => useAiViewState(store)), store, scope, calls };
}

test("生成期间可看历史和翻页，重复点击不发 POST，旧区间不会抢回视图", async (t) => {
  const slow = deferred();
  const { mount, store, calls } = fixture(t);
  store.generateAiReport = (days) => { calls.push(["generate", days]); return slow.promise; };
  const view = mount();
  await view.initialize();
  assert.equal(view.canGenerate.value, true);
  const pending = view.generate();
  assert.equal(view.generating.value, true);
  assert.equal(view.canGenerate.value, false);
  await view.generate();
  await view.go(2);
  await view.open(oldReport);
  assert.equal(view.report.value.id, oldReport.id);
  view.selectPeriod(30);
  assert.equal(view.report.value, null);
  await view.open(oldReport);
  slow.resolve(created);
  await pending;
  assert.equal(view.report.value.id, oldReport.id);
  assert.equal(view.period.value, 30);
  assert.equal(view.page.value, 2);
  assert.deepEqual(calls.filter(([type]) => type === "generate"), [["generate", 7]]);
  assert.ok(!calls.some(([type, id]) => type === "open" && id === created.id));
  assert.match(view.message.value, /最近 7 天的报告已生成并保存/);
  assert.equal(view.canGenerate.value, true);
});

test("生成后读取详情期间打开历史报告，稍晚的详情不能覆盖用户选择", async (t) => {
  const detail = deferred(), detailRequested = deferred();
  const { mount, store } = fixture(t);
  store.getAiReport = (id) => {
    if (id === oldReport.id) return Promise.resolve(oldReport);
    detailRequested.resolve();
    return detail.promise;
  };
  const view = mount();
  await view.initialize();
  const pending = view.generate();
  await detailRequested.promise;
  await view.open(oldReport);
  detail.resolve({ ...created, summaryJson: { validDays: 3 } });
  await pending;
  assert.equal(view.report.value.id, oldReport.id);
  assert.match(view.message.value, /已生成并保存/);
});

test("G4 已保存而 G6 暂时失败时，保留已保存状态、指引从历史找摘要", async (t) => {
  const { mount, calls } = fixture(t, { getAiReport: async () => { throw apiError("offline"); } });
  const view = mount();
  await view.initialize();
  await view.generate();
  assert.equal(view.report.value.id, created.id);
  assert.match(view.error.value, /报告已保存.*历史.*勿重复生成/);
  assert.match(view.message.value, /已生成并保存/);
  assert.equal(view.needsHistoryCheck.value, false);
  assert.equal(calls.filter(([type]) => type === "generate").length, 1);
});

test("G4 响应超时不自动重试，须成功刷新历史首页后才恢复生成", async (t) => {
  let readsFail = false;
  const { mount, store, calls } = fixture(t);
  store.generateAiReport = async (days) => {
    calls.push(["generate", days]);
    throw apiError("接口请求超时", { cause: { code: "ECONNABORTED" } });
  };
  const list = store.listAiReports;
  store.listAiReports = (page) => readsFail ? Promise.reject(apiError("读历史失败")) : list(page);
  const view = mount();
  await view.initialize();
  await view.go(2);
  await view.generate();
  assert.equal(view.canGenerate.value, false);
  assert.match(view.error.value, /超时.*刷新历史.*避免重复/);
  await view.generate();
  readsFail = true;
  await view.refreshHistory();
  assert.equal(view.needsHistoryCheck.value, true);
  readsFail = false;
  await view.refreshHistory();
  assert.deepEqual(calls.at(-1), ["history", 1]);
  assert.equal(view.page.value, 1);
  assert.equal(view.needsHistoryCheck.value, false);
  assert.equal(view.canGenerate.value, true);
  assert.equal(calls.filter(([type]) => type === "generate").length, 1);
});

test("DEGRADED 仍成功保存并读取统计，等待结束后可从历史回看", async (t) => {
  const degraded = { ...created, status: "DEGRADED", content: "", notice: "模型无可用建议，仅保留统计值。" };
  const { mount } = fixture(t, {
    generateAiReport: async () => degraded,
    getAiReport: async () => ({ ...degraded, summaryJson: { validDays: 3 } }),
  });
  const view = mount();
  await view.initialize();
  await view.generate();
  assert.equal(view.report.value.status, "DEGRADED");
  assert.equal(view.report.value.summaryJson.validDays, 3);
  assert.equal(view.report.value.notice, degraded.notice);
  assert.match(view.message.value, /统计值已保存.*未提供模型调整建议/);
  assert.equal(view.error.value, "");
});

test("页面卸载后不读取旧 G4 详情，重新进入时看见待完成状态且完成后更新历史", async (t) => {
  const slow = deferred();
  const { mount, store, scope, calls } = fixture(t);
  store.generateAiReport = async () => {
    store.aiPendingPeriod.value = 7;
    try { return await slow.promise; }
    finally { store.aiPendingPeriod.value = null; }
  };
  const view = mount();
  await view.initialize();
  const pending = view.generate();
  scope.stop();
  const nextScope = effectScope();
  t.after(() => nextScope.stop());
  const nextView = nextScope.run(() => useAiViewState(store));
  await nextView.initialize();
  assert.equal(nextView.generatingPeriod.value, 7);
  assert.equal(nextView.canGenerate.value, false);
  const historyReads = calls.filter(([type]) => type === "history").length;
  slow.resolve(created);
  await pending;
  await nextTick();
  assert.equal(nextView.canGenerate.value, true);
  assert.equal(nextView.report.value, null);
  assert.equal(calls.filter(([type]) => type === "history").length, historyReads + 1);
  assert.ok(!calls.some(([type]) => type === "open"));
});

test("管理员可热切换本地模型与阿里云 API 模式，普通用户只读", async (t) => {
  let settings = { mode: "LOCAL", apiConfigured: true, localModel: "qwen3:test", localModelName: "Qwen3 Test",
    apiModel: "qwen-plus", apiModelName: "Qwen Plus" };
  const { mount } = fixture(t, {
    user: ref({ username: "root", role: "ADMIN" }),
    aiSettings: async () => settings,
    switchAiMode: async (mode) => {
      settings = { ...settings, mode: String(mode).toUpperCase(), switchedBy: "root", switchedAt: "2026-12-29 23:10:00" };
      return settings;
    },
  });
  const view = mount();
  await view.initialize();
  assert.equal(view.canSwitchMode.value, true);
  assert.equal(view.activeMode.value, "LOCAL");
  await view.switchMode("API");
  assert.equal(view.activeMode.value, "API");
  assert.equal(view.aiSettings.value.switchedBy, "root");
  assert.match(view.message.value, /已热切换到阿里云 API 模式/);
  await view.switchMode("LOCAL");
  assert.equal(view.activeMode.value, "LOCAL");
  assert.match(view.message.value, /已热切换到本地模型模式/);

  const plain = fixture(t, { user: ref({ username: "alice", role: "USER" }) });
  const plainView = plain.mount();
  await plainView.initialize();
  assert.equal(plainView.canSwitchMode.value, false);
});
