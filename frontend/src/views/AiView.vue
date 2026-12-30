<script setup>
import { computed, onMounted } from "vue";
import { useData } from "../lib/useData.js";
import { useAiViewState } from "../lib/aiViewState.js";
import { today } from "../lib/domain.js";
import {
  CONSENT_SCOPE_LABEL,
  DEMO_NOTICE,
  FACTS_NOTICE,
  RECORDED_INTAKE_NOTICE,
  formatDateTime,
  reportSections,
  statusLabel,
  statusTone,
  summaryMetrics,
} from "../lib/ai.js";

const { consent, report, history, period, page, pages, isDemo, error, message, consentBusy,
  generatingPeriod, generating, canGenerate, historyBusy, detailBusy, deleteBusy, needsHistoryCheck,
  aiSettings, settingsBusy, canSwitchMode, activeMode, switchMode,
  selectPeriod, generate, open, remove, grant, revoke, initialize, refreshHistory, go } = useAiViewState(useData());
const sections = computed(() => reportSections(report.value));
const metrics = computed(() => summaryMetrics(report.value?.summaryJson));
onMounted(initialize);
</script>
<template>
  <div class="page-heading">
    <div>
      <p class="eyebrow">READ YOUR PATTERN</p>
      <h1>把记录，读成一句话。</h1>
      <p class="muted">{{ FACTS_NOTICE }}</p>
    </div>
    <div class="segmented" aria-label="分析区间">
      <button :aria-pressed="period === 7" @click="selectPeriod(7)">7 天</button
      ><button :aria-pressed="period === 30" @click="selectPeriod(30)">30 天</button>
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
        当前是本地演示模式，没有后端与模型服务。你可以用本机演示数据查看「仅统计值」的效果。
      </p>
      <p class="caption">{{ DEMO_NOTICE }}</p>
    </template>
    <template v-else>
      <p class="muted">
        授权范围：<b>{{ CONSENT_SCOPE_LABEL }}</b>。授权后，模型只接收选择建议所需的信息，不接收用户名、手机号或姓名。本地模式在服务端本地推理；API 模式会把仅含统计值与基础档案的摘要发送至阿里云百炼。
      </p>
      <ul class="ai-scope">
        <li>报告事实和统计卡片使用同一份服务端统计快照。</li>
        <li>可随时撤回；撤回后不能再提交新分析，历史报告仍可查看与删除。</li>
        <li>没有可用的模型建议时保留统计值，并标记「仅统计值」。</li>
      </ul>
      <p v-if="consent?.granted" class="caption">
        最近一次授权：{{ formatDateTime(consent.grantedAt) }}
        <span v-if="consent.revokedAt"> · 最近撤回：{{ formatDateTime(consent.revokedAt) }}</span>
      </p>
      <div class="actions">
        <button
          v-if="!consent?.granted"
          class="button"
          :disabled="consentBusy"
          @click="grant"
        >
          {{ consentBusy ? "处理中…" : "开启 AI 分析授权" }}
        </button>
        <button
          v-else
          class="button ghost"
          :disabled="consentBusy"
          @click="revoke"
        >
          撤回授权
        </button>
      </div>
    </template>
  </section>

  <section v-if="!isDemo" class="card">
    <div class="section-heading">
      <h2>模型服务 · 热切换</h2>
      <span :class="activeMode === 'API' ? 'badge' : 'badge warm'">
        {{ activeMode === "API" ? "阿里云 API 模式" : activeMode === "LOCAL" ? "本地模型模式" : "读取中…" }}
      </span>
    </div>
    <p class="muted">
      本地 Ollama 与阿里云百炼 API 可随时切换；点击按钮立即生效，无需重启后端，只影响之后生成的报告。
    </p>
    <div class="segmented" role="group" aria-label="AI 模型服务模式">
      <button
        type="button"
        :aria-pressed="activeMode === 'LOCAL'"
        :disabled="!canSwitchMode || settingsBusy || !aiSettings"
        @click="switchMode('LOCAL')"
      >本地模型（Ollama）</button>
      <button
        type="button"
        :aria-pressed="activeMode === 'API'"
        :disabled="!canSwitchMode || settingsBusy || !aiSettings || !aiSettings.apiConfigured"
        @click="switchMode('API')"
      >阿里云 API</button>
    </div>
    <p v-if="aiSettings" class="caption">
      本地：{{ aiSettings.localModelName }}（{{ aiSettings.localModel }}） ·
      阿里云：{{ aiSettings.apiModelName }}（{{ aiSettings.apiModel }}）
    </p>
    <p v-if="aiSettings && !aiSettings.apiConfigured" class="caption">
      服务端尚未配置环境变量 AI_API_KEY，API 模式暂不可切换。
    </p>
    <p v-if="!canSwitchMode" class="caption">
      当前账号不是管理员，仅可查看当前模式；请使用管理员账号切换。
    </p>
    <p v-if="settingsBusy" class="caption" role="status">正在切换模型模式…</p>
    <p v-else-if="aiSettings?.switchedAt" class="caption">
      最近切换：{{ formatDateTime(aiSettings.switchedAt) }}<span v-if="aiSettings.switchedBy"> · 操作人 {{ aiSettings.switchedBy }}</span>
    </p>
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
        :disabled="!canGenerate"
        @click="generate"
      >
        {{ generating ? "生成处理中…" : isDemo ? "用本地数据看统计值" : "生成分析报告" }}
      </button>
      <span v-if="isDemo" class="caption">演示模式只展示本地统计值，不调用模型。</span>
      <span v-else-if="generatingPeriod != null" class="caption" role="status">
        正在生成最近 {{ generatingPeriod }} 天的报告。{{ activeMode === "API" ? "已调用阿里云百炼 API，通常数秒内返回。" : "本地模型冷启动可能需要约 1 分钟。" }}你可以同时查看历史或离开本页。
      </span>
      <span v-else-if="generating" class="caption" role="status">正在读取已保存的报告及统计摘要…</span>
      <span v-else-if="needsHistoryCheck" class="caption">请先使用下方「刷新历史报告」，确认是否已保存。</span>
      <span v-else class="caption">生成期间可继续查看历史报告。</span>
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
    <div v-else-if="report.status !== 'SUCCESS'" class="empty">
      本报告仅展示统计值，不提供模型调整建议。
    </div>

    <h3 class="ai-metrics-title">统计值核对</h3>
    <p class="caption">{{ RECORDED_INTAKE_NOTICE }}</p>
    <div v-if="metrics.length" class="grid-3 ai-metrics">
      <div v-for="metric in metrics" :key="metric.label" class="ai-metric">
        <small>{{ metric.label }}</small>
        <div class="ai-metric-value">
          <b>{{ metric.value }}</b><span v-if="metric.unit">{{ metric.unit }}</span>
        </div>
      </div>
    </div>
    <p v-else class="caption">暂未读取到统计摘要，可在历史报告中重新查看。</p>
    <p v-if="report.notice" class="caption">{{ report.notice }}</p>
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
      <div class="actions">
        <button class="button ghost" :disabled="historyBusy" @click="refreshHistory">刷新历史报告</button>
        <span v-if="historyBusy" class="caption" role="status">正在加载历史…</span>
      </div>
      <div v-if="history && !history.list.length" class="empty">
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
          <button class="button ghost" :disabled="detailBusy || deleteBusy" @click="open(item)">
            查看
          </button>
          <button class="button danger" :disabled="detailBusy || deleteBusy" @click="remove(item)">
            删除
          </button>
        </div>
      </div>
      <div v-if="pages > 1" class="pager">
        <button class="button ghost" :disabled="historyBusy || page <= 1" @click="go(page - 1)">上一页</button>
        <span class="caption">第 {{ page }} / {{ pages }} 页</span>
        <button class="button ghost" :disabled="historyBusy || page >= pages" @click="go(page + 1)">下一页</button>
      </div>
    </template>
    <p class="caption">
      报告只属于当前账户；其他人无法查看或删除。删除为物理删除，不可恢复。
    </p>
  </section>
</template>
