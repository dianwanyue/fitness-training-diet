<script setup>
import { ref, computed, onMounted } from "vue";
import { useData } from "../lib/useData.js";
import { today } from "../lib/domain.js";
import {
  CONSENT_SCOPE,
  CONSENT_SCOPE_LABEL,
  DEMO_NOTICE,
  buildDemoReport,
  formatDateTime,
  parseReportSections,
  statusLabel,
  statusTone,
  summaryMetrics,
} from "../lib/ai.js";

const {
  data,
  mode,
  aiConsent,
  grantAiConsent,
  revokeAiConsent,
  generateAiReport,
  listAiReports,
  getAiReport,
  deleteAiReport,
} = useData();

const consent = ref(null);
const report = ref(null);
const history = ref(null);
const period = ref(7);
const page = ref(1);
const pageSize = 7;
const working = ref("");
const error = ref("");
const message = ref("");

const isDemo = computed(() => mode.value === "demo");
const sections = computed(() => parseReportSections(report.value?.content));
const metrics = computed(() => summaryMetrics(report.value?.summaryJson));
const statsOnly = computed(() => report.value && report.value.status !== "SUCCESS");
const pages = computed(() => {
  if (!history.value) return 1;
  return Math.max(1, Math.ceil(history.value.total / pageSize));
});

function fail(cause) {
  error.value = cause?.message || "操作失败，请稍后重试。";
  if (cause?.code === 5001) consent.value = { ...(consent.value || {}), granted: false };
}

async function loadConsent() {
  if (isDemo.value) return;
  try {
    consent.value = await aiConsent();
  } catch (cause) {
    fail(cause);
  }
}

async function loadHistory(next = page.value) {
  if (isDemo.value) return;
  working.value = "history";
  try {
    const result = await listAiReports(next, pageSize);
    history.value = result;
    page.value = result.page;
  } catch (cause) {
    fail(cause);
  } finally {
    working.value = "";
  }
}

async function grant() {
  error.value = "";
  message.value = "";
  working.value = "consent";
  try {
    consent.value = { ...(consent.value || {}), ...(await grantAiConsent(CONSENT_SCOPE)) };
    message.value = "已开启 AI 分析授权。你可以随时撤回。";
  } catch (cause) {
    fail(cause);
  } finally {
    working.value = "";
  }
}

async function revoke() {
  error.value = "";
  message.value = "";
  working.value = "consent";
  try {
    const result = await revokeAiConsent();
    consent.value = { ...(consent.value || {}), granted: false, revokedAt: result.revokedAt };
    message.value = "已撤回授权。已生成的报告仍可查看与删除，但不会再生成新报告。";
  } catch (cause) {
    fail(cause);
  } finally {
    working.value = "";
  }
}

async function generate() {
  error.value = "";
  message.value = "";
  if (isDemo.value) {
    report.value = buildDemoReport(data.value, period.value, today());
    return;
  }
  if (!consent.value?.granted) {
    error.value = "请先开启 AI 分析授权，再生成报告。";
    return;
  }
  working.value = "generate";
  try {
    const created = await generateAiReport(period.value);
    // G4 响应按契约不含 summaryJson（DS15 只在 G6 详情返回），补一次详情以便核对统计值
    report.value = created?.summaryJson ? created : await getAiReport(created.id);
    message.value = "报告已生成并保存，可在下方历史中回看。";
    page.value = 1;
    await loadHistory(1);
  } catch (cause) {
    fail(cause);
  } finally {
    working.value = "";
  }
}

async function open(item) {
  error.value = "";
  message.value = "";
  working.value = "detail";
  try {
    report.value = await getAiReport(item.id);
  } catch (cause) {
    fail(cause);
  } finally {
    working.value = "";
  }
}

async function remove(item) {
  if (!globalThis.confirm(`删除 ${item.periodStart} 至 ${item.periodEnd} 的报告？删除后不可恢复。`)) return;
  error.value = "";
  message.value = "";
  working.value = "delete";
  try {
    await deleteAiReport(item.id);
    if (String(report.value?.id) === String(item.id)) report.value = null;
    message.value = "报告已删除。";
    await loadHistory(page.value);
  } catch (cause) {
    fail(cause);
  } finally {
    working.value = "";
  }
}

function go(next) {
  if (next < 1 || next > pages.value) return;
  loadHistory(next);
}

onMounted(async () => {
  await loadConsent();
  await loadHistory(1);
});
</script>
<template>
  <div class="page-heading">
    <div>
      <p class="eyebrow">READ YOUR PATTERN</p>
      <h1>把记录，读成一句话。</h1>
      <p class="muted">
        先由服务端把统计值算清，再由本地模型组织语言；数字不交给模型计算。
      </p>
    </div>
    <div class="segmented" aria-label="分析区间">
      <button :aria-pressed="period === 7" @click="period = 7">7 天</button
      ><button :aria-pressed="period === 30" @click="period = 30">30 天</button>
    </div>
  </div>

  <p v-if="error" class="error" role="alert">{{ error }}</p>
  <p v-if="message" class="success" role="status">{{ message }}</p>

  <section class="card">
    <div class="section-heading">
      <h2>1 · 授权与范围</h2>
      <span :class="consent?.granted ? 'badge' : 'badge warm'">
        {{
          isDemo
            ? "本地演示 · 不调用模型"
            : consent?.granted
              ? "已授权"
              : "未授权"
        }}
      </span>
    </div>
    <template v-if="isDemo">
      <p class="muted">
        当前是本地演示模式，没有后端与模型服务。你可以用本机演示数据查看「仅统计值」的效果，
        页面不会伪造分析结论；需要生成解释文本时，请切换到真实后端模式。
      </p>
      <p class="caption">{{ DEMO_NOTICE }}</p>
    </template>
    <template v-else>
      <p class="muted">
        授权后，服务端才会把统计摘要发送给本地模型：
        <b>{{ CONSENT_SCOPE_LABEL }}</b
        >。摘要只含统计值与基础档案，不含用户名、手机号与姓名。
      </p>
      <ul class="ai-scope">
        <li>统计值由后端按 F1–F3 同一口径算出，模型只负责组织语言。</li>
        <li>可随时撤回；撤回后不再生成新报告，已生成的报告仍可查看与删除。</li>
        <li>模型不可用时保留统计值并标记「仅统计值」，不编造结论。</li>
      </ul>
      <p v-if="consent?.granted" class="caption">
        最近一次授权：{{ formatDateTime(consent.grantedAt) }}
        <span v-if="consent.revokedAt"> · 最近撤回：{{ formatDateTime(consent.revokedAt) }}</span>
      </p>
      <div class="actions">
        <button
          v-if="!consent?.granted"
          class="button"
          :disabled="working === 'consent'"
          @click="grant"
        >
          {{ working === "consent" ? "处理中…" : "开启 AI 分析授权" }}
        </button>
        <button
          v-else
          class="button ghost"
          :disabled="working === 'consent'"
          @click="revoke"
        >
          撤回授权
        </button>
      </div>
    </template>
  </section>

  <section class="card">
    <div class="section-heading">
      <h2>2 · 生成分析</h2>
      <span class="caption">{{ period }} 天 · 截至 {{ today() }}</span>
    </div>
    <p class="muted">
      分析区间为最近 {{ period }} 天（含今天）。区间内有效记录少于 3 天时不生成报告。
    </p>
    <div class="actions">
      <button
        class="button"
        :disabled="working === 'generate' || (!isDemo && !consent?.granted)"
        @click="generate"
      >
        {{
          working === "generate"
            ? "生成中，模型可能需要数十秒…"
            : isDemo
              ? "用本地数据看统计值"
              : "生成分析报告"
        }}
      </button>
      <span class="caption">
        {{
          isDemo
            ? "演示模式只展示本地统计值，不调用模型。"
            : "生成过程不会阻塞其他页面操作。"
        }}
      </span>
    </div>
  </section>

  <section v-if="report" class="card" aria-live="polite">
    <div class="section-heading">
      <h2>分析结果</h2>
      <span :class="statusTone(report.status)">{{ statusLabel(report.status) }}</span>
    </div>
    <p class="caption">
      {{ report.periodStart }} 至 {{ report.periodEnd }}（{{ report.periodDays }} 天） ·
      有效记录 {{ report.validDays }} 天 · 生成于 {{ formatDateTime(report.createdAt) }}
    </p>

    <div v-if="sections.length" class="ai-sections">
      <article v-for="section in sections" :key="section.title">
        <h3>{{ section.title }}</h3>
        <p>{{ section.body }}</p>
      </article>
    </div>
    <div v-else class="empty">
      本次没有生成解释文本，仅保留统计值。这通常表示模型服务不可用或输出为空。
    </div>

    <h3 class="ai-metrics-title">统计值核对</h3>
    <div v-if="metrics.length" class="grid-3 ai-metrics">
      <div v-for="metric in metrics" :key="metric.label" class="ai-metric">
        <small>{{ metric.label }}</small>
        <div class="ai-metric-value">
          <b>{{ metric.value }}</b><span v-if="metric.unit">{{ metric.unit }}</span>
        </div>
      </div>
    </div>
    <p v-else class="caption">该报告没有可用的统计摘要，请重新生成。</p>
    <p v-if="statsOnly" class="caption">{{ report.notice }}</p>
    <p class="caption">
      模型：{{ report.modelName || "未记录" }} · {{ report.modelVersion || "—" }}。
      结果仅供一般健身参考，不构成医疗或营养处方。
    </p>
  </section>

  <section class="card">
    <div class="section-heading">
      <h2>历史报告</h2>
      <span v-if="history" class="caption">共 {{ history.total }} 份</span>
    </div>
    <p v-if="isDemo" class="empty">
      本地演示模式不保存报告历史；切换到真实后端模式后，报告会保存在服务端。
    </p>
    <template v-else>
      <p v-if="working === 'history'" role="status">正在加载历史…</p>
      <div v-else-if="history && !history.list.length" class="empty">
        还没有报告。开启授权后生成第一份分析。
      </div>
      <div v-for="item in history?.list || []" :key="item.id" class="list-row">
        <div>
          <b>{{ item.periodStart }} 至 {{ item.periodEnd }}</b>
          <p class="caption">
            {{ item.periodDays }} 天 · 有效 {{ item.validDays }} 天 ·
            {{ formatDateTime(item.createdAt) }} ·
            <span :class="statusTone(item.status)">{{ statusLabel(item.status) }}</span>
          </p>
        </div>
        <div class="row">
          <button class="button ghost" :disabled="working === 'detail'" @click="open(item)">
            查看
          </button>
          <button class="button danger" :disabled="working === 'delete'" @click="remove(item)">
            删除
          </button>
        </div>
      </div>
      <div v-if="pages > 1" class="pager">
        <button class="button ghost" :disabled="page <= 1" @click="go(page - 1)">上一页</button>
        <span class="caption">第 {{ page }} / {{ pages }} 页</span>
        <button class="button ghost" :disabled="page >= pages" @click="go(page + 1)">下一页</button>
      </div>
    </template>
    <p class="caption">
      报告只属于当前账户；其他人无法查看或删除。删除为物理删除，不可恢复。
    </p>
  </section>
</template>
