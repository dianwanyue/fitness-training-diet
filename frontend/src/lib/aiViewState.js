import { computed, onScopeDispose, ref, watch } from "vue";
import { CONSENT_SCOPE, buildDemoReport } from "./ai.js";
import { today } from "./domain.js";

export function useAiViewState(store, { confirmDelete = (message) => globalThis.confirm(message) } = {}) {
  const { data, mode, user, aiPendingPeriod, aiConsent, grantAiConsent, revokeAiConsent,
    generateAiReport, listAiReports, getAiReport, deleteAiReport, aiSettings: fetchAiSettings, switchAiMode } = store;
  const consent = ref(null), report = ref(null), history = ref(null), period = ref(7), page = ref(1);
  const consentBusy = ref(false), historyBusy = ref(false), detailBusy = ref(false), deleteBusy = ref(false);
  const settingsBusy = ref(false), aiSettings = ref(null);
  const submittingPeriod = ref(null), needsHistoryCheck = ref(false);
  const error = ref(""), message = ref("");
  const isDemo = computed(() => mode.value === "demo");
  const canSwitchMode = computed(() => user.value?.role === "ADMIN");
  const activeMode = computed(() => aiSettings.value?.mode || "");
  const generatingPeriod = aiPendingPeriod;
  const generating = computed(() => submittingPeriod.value != null || generatingPeriod.value != null);
  const canGenerate = computed(() => !generating.value && (isDemo.value ||
    (consent.value?.granted === true && !consentBusy.value && !needsHistoryCheck.value)));
  const pageSize = 7;
  const pages = computed(() => Math.max(1, Math.ceil((history.value?.total ?? 0) / pageSize)));
  let active = true, resultRevision = 0, historyRevision = 0, historyTarget = 1;
  onScopeDispose(() => { active = false; });

  function clearFeedback() { error.value = ""; message.value = ""; }
  function fail(cause) { if (active) error.value = cause?.message || "操作失败，请稍后重试。"; }
  function selectPeriod(next) {
    if (next === period.value) return;
    period.value = next;
    ++resultRevision;
    report.value = null;
  }

  async function loadConsent() {
    if (isDemo.value || consentBusy.value) return;
    consentBusy.value = true;
    try {
      const result = await aiConsent();
      if (active) consent.value = result;
    } catch (cause) { fail(cause); }
    finally { consentBusy.value = false; }
  }

  async function loadHistory(next = historyTarget, { confirmSaved = false } = {}) {
    if (!active || isDemo.value || !user.value) return;
    historyTarget = next;
    const revision = ++historyRevision;
    historyBusy.value = true;
    try {
      const result = await listAiReports(next, pageSize);
      if (!active || revision !== historyRevision) return;
      const lastPage = Math.max(1, Math.ceil(result.total / pageSize));
      if (result.page > lastPage) return loadHistory(lastPage, { confirmSaved });
      history.value = result;
      historyTarget = page.value = result.page;
      if (confirmSaved) needsHistoryCheck.value = false;
    } catch (cause) {
      if (revision === historyRevision) fail(cause);
    } finally {
      if (revision === historyRevision) historyBusy.value = false;
    }
  }

  async function changeConsent(grant) {
    if (consentBusy.value || isDemo.value) return;
    clearFeedback();
    consentBusy.value = true;
    try {
      const updated = await (grant ? grantAiConsent(CONSENT_SCOPE) : revokeAiConsent());
      if (!active) return;
      consent.value = { ...(consent.value || {}), ...updated };
      message.value = grant ? "已开启 AI 分析授权。你可以随时撤回。" :
        "已撤回授权，不能再提交新分析。历史报告仍可查看与删除。";
    } catch (cause) { fail(cause); }
    finally { consentBusy.value = false; }
  }

  async function loadSettings() {
    if (isDemo.value || !fetchAiSettings) return;
    try {
      const result = await fetchAiSettings();
      if (active) aiSettings.value = result;
    } catch (cause) { fail(cause); }
  }

  async function switchMode(next) {
    if (settingsBusy.value || isDemo.value || !switchAiMode) return;
    clearFeedback();
    settingsBusy.value = true;
    try {
      const updated = await switchAiMode(next);
      if (!active) return;
      aiSettings.value = updated;
      message.value = updated?.mode === "API"
        ? "已热切换到阿里云 API 模式，立即生效，无需重启后端。"
        : "已热切换到本地模型模式，立即生效，无需重启后端。";
    } catch (cause) { fail(cause); }
    finally { settingsBusy.value = false; }
  }

  async function generate() {
    if (!canGenerate.value) return;
    clearFeedback();
    const submitted = period.value, selection = ++resultRevision;
    if (isDemo.value) {
      report.value = buildDemoReport(data.value, submitted, today());
      return;
    }
    const account = user.value?.username;
    const isCurrent = () => active && account != null && user.value?.username === account && !isDemo.value;
    submittingPeriod.value = submitted;
    try {
      let created;
      try { created = await generateAiReport(submitted); }
      catch (cause) {
        if (!isCurrent()) return;
        if (cause?.code === 5001) {
          await loadConsent();
          fail(cause);
        } else if (cause?.status == null || cause.status >= 500) {
          needsHistoryCheck.value = true;
          const timedOut = ["ECONNABORTED", "ETIMEDOUT"].includes(cause?.cause?.code);
          error.value = `${timedOut ? "等待服务响应超时。" : ""}未确认报告是否已保存。请先刷新历史报告确认结果，避免重复提交。`;
        } else fail(cause);
        return;
      }
      if (!isCurrent()) return;

      if (selection === resultRevision) {
        // G4 confirms persistence. A failed G6 read must never encourage a second G4.
        report.value = created;
        try {
          const detail = created.summaryJson ? created : await getAiReport(created.id);
          if (!isCurrent()) return;
          if (selection === resultRevision) report.value = detail;
        } catch {
          if (!isCurrent()) return;
          if (selection === resultRevision) error.value = "报告已保存，但暂时读不到统计摘要。请在历史中点「查看」，勿重复生成。";
        }
      }
      message.value = created.status === "DEGRADED"
        ? `最近 ${submitted} 天的统计值已保存，本次未提供模型调整建议。可在历史中回看。`
        : `最近 ${submitted} 天的报告已生成并保存，可在历史中回看。`;
      await loadHistory();
    } finally { submittingPeriod.value = null; }
  }

  async function open(item) {
    if (detailBusy.value || deleteBusy.value) return;
    clearFeedback();
    const selection = ++resultRevision;
    detailBusy.value = true;
    try {
      const detail = await getAiReport(item.id);
      if (active && selection === resultRevision) report.value = detail;
    } catch (cause) { if (selection === resultRevision) fail(cause); }
    finally { detailBusy.value = false; }
  }

  async function remove(item) {
    if (detailBusy.value || deleteBusy.value ||
      !confirmDelete(`删除 ${item.periodStart} 至 ${item.periodEnd} 的报告？删除后不可恢复。`)) return;
    clearFeedback();
    deleteBusy.value = true;
    try {
      await deleteAiReport(item.id);
      if (!active) return;
      if (String(report.value?.id) === String(item.id)) {
        ++resultRevision;
        report.value = null;
      }
      message.value = "报告已删除。";
      await loadHistory();
    } catch (cause) { fail(cause); }
    finally { deleteBusy.value = false; }
  }

  // If the current view was remounted mid-request, the old view won't publish results here.
  // Refresh history when that account's request finishes, without resetting the selected page.
  watch(generatingPeriod, (next, previous) => {
    if (previous != null && next == null && submittingPeriod.value == null) void loadHistory();
  });

  return { consent, report, history, period, page, pages, isDemo, error, message, consentBusy,
    generatingPeriod, generating, canGenerate, historyBusy, detailBusy, deleteBusy, needsHistoryCheck,
    aiSettings, settingsBusy, canSwitchMode, activeMode, switchMode,
    selectPeriod, generate, open, remove, grant: () => changeConsent(true), revoke: () => changeConsent(false),
    initialize: () => Promise.all([loadConsent(), loadHistory(1), loadSettings()]),
    refreshHistory() {
      if (!historyBusy.value) return loadHistory(needsHistoryCheck.value ? 1 : historyTarget, { confirmSaved: true });
    },
    go(next) { if (!historyBusy.value && next >= 1 && next <= pages.value) return loadHistory(next); },
  };
}
