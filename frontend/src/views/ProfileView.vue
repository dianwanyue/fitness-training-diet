<script setup>
import { ref, reactive } from "vue";
import { useRouter } from "vue-router";
import { useData } from "../lib/useData.js";
import { today, isBusinessDate } from "../lib/domain.js";
import { getBaseUrl } from "../lib/http.js";
const { data, user, busy, fitnessPresets, saveProfile: persistProfile, saveGoal: persistGoal, saveFitnessGoal, logout } = useData(),
  router = useRouter(),
  serverBase = getBaseUrl();
const goalSaving = ref(false), goalFeedback = ref(""), goalError = ref("");
const profile = reactive({ ...data.value.profile }),
  goal = reactive({
    effectiveDate: today(),
    kcal: 2100,
    protein: 120,
    carbs: 250,
    fat: 60,
  });
const error = ref(""),
  message = ref("");
async function saveProfile() {
  error.value = "";
  message.value = "";
  if (
    !profile.nickname?.trim() ||
    !Number.isFinite(Number(profile.height)) ||
    profile.height < 100 ||
    profile.height > 250 ||
    (profile.birthday &&
      (!isBusinessDate(profile.birthday) || profile.birthday > today()))
  ) {
    error.value = "请填写昵称、100–250 cm 身高及有效出生日期";
    return;
  }
  try {
    await persistProfile({ ...profile, nickname: profile.nickname.trim() });
    Object.assign(profile, data.value.profile);
    message.value = "个人资料已保存";
  } catch (e) {
    error.value = e.message;
  }
}
async function saveGoal() {
  error.value = "";
  message.value = "";
  if (
    !isBusinessDate(goal.effectiveDate) ||
    ["kcal", "protein", "carbs", "fat"].some(
      (k) => !Number.isFinite(Number(goal[k])) || Number(goal[k]) < 0,
    ) ||
    goal.kcal < 500 || goal.kcal > 6000 ||
    goal.protein > 1000 ||
    goal.carbs > 1000 ||
    goal.fat > 1000
  ) {
    error.value = "请填写有效生效日期；能量 500–6000 kcal，营养素 0–1000 g";
    return;
  }
  try {
    await persistGoal({ ...goal });
    message.value = "目标已保存；其他生效日期的历史保持不变";
  } catch (e) {
    error.value = e.message;
  }
}
async function changeGoal(goal) {
  if (goalSaving.value || data.value.profile.fitnessGoal === goal) return;
  goalError.value = ""; goalFeedback.value = "";
  goalSaving.value = true;
  try {
    await saveFitnessGoal(goal);
    goalFeedback.value = `健身目标已更新为「${data.value.profile.fitnessGoalLabel}」，已绑定「${data.value.profile.presetPlanTitle}」训练计划。`;
  } catch (e) {
    goalError.value = e.message || "目标保存失败，请稍后重试";
  } finally { goalSaving.value = false; }
}
async function exit() {
  try {
    await logout();
    await router.replace("/");
  } catch (e) {
    error.value = e.message;
  }
}
</script>
<template>
  <div class="page-heading">
    <div>
      <p class="eyebrow">YOUR OWN PACE</p>
      <h1>为自己，设定一个方向。</h1>
      <p class="muted">
        {{ user.username }} · 已登录，记录由服务器保存
      </p>
    </div>
    <button class="button secondary" :disabled="busy" @click="exit">
      退出登录
    </button>
  </div>
  <p v-if="error" class="error" role="alert">{{ error }}</p>
  <p v-if="message" class="success" role="status">{{ message }}</p>
  <section class="card">
    <div class="section-heading">
      <h2>健身目标与配套训练计划</h2>
      <span class="badge">{{ data.profile.fitnessGoalLabel || "未选择" }}</span>
    </div>
    <p class="muted">
      当前目标：<b>{{ data.profile.fitnessGoalLabel || "尚未选择" }}</b>
      <span v-if="data.profile.presetPlanTitle"> · 已绑定计划：{{ data.profile.presetPlanTitle }}</span>
    </p>
    <p class="caption">更换目标后，系统会按新目标绑定对应的入门训练计划，并保留已有历史计划与记录。</p>
    <div class="button-row" role="group" aria-label="健身目标">
      <button v-for="preset in fitnessPresets" :key="preset.goal" type="button" class="button ghost"
        :aria-pressed="data.profile.fitnessGoal === preset.goal" :disabled="goalSaving"
        @click="changeGoal(preset.goal)">{{ preset.label }}</button>
    </div>
    <p v-if="goalError" class="error" role="alert">{{ goalError }}</p>
    <p v-if="goalFeedback" class="success" role="status">{{ goalFeedback }}</p>
  </section>
  <div class="grid-2">
    <section class="card">
      <h2>个人资料</h2>
      <form class="stack" @submit.prevent="saveProfile">
        <label class="field"
          >昵称<input
            v-model="profile.nickname"
            required
            maxlength="32"
            autocomplete="nickname" /></label
        ><label class="field"
          >身高（cm）<input
            v-model.number="profile.height"
            type="number"
            min="100"
            max="250"
            step="0.1"
            required /></label
        ><div class="field-group">
          <label class="field"
            >出生日期（可选）<input
              v-model="profile.birthday"
              type="date"
              :max="today()"
          /></label>
          <small
            v-if="isBusinessDate(profile.birthday)"
            class="date-echo"
            aria-hidden="true"
            >已选：{{ profile.birthday }}</small
          >
        </div><button class="button" :disabled="busy">保存资料</button>
      </form>
    </section>
    <section class="card">
      <h2>每日营养目标</h2>
      <form class="stack" @submit.prevent="saveGoal">
        <div class="field-group">
          <label class="field"
            >生效日期<input v-model="goal.effectiveDate" type="date" required
          /></label>
          <small
            v-if="isBusinessDate(goal.effectiveDate)"
            class="date-echo"
            aria-hidden="true"
            >已选：{{ goal.effectiveDate }}</small
          >
        </div>
        <div class="form-grid">
          <label class="field"
            >能量（kcal）<input
              v-model.number="goal.kcal"
              type="number"
              min="500"
              max="6000"
              step="1"
              required /></label
          ><label class="field"
            >蛋白质（g）<input
              v-model.number="goal.protein"
              type="number"
              min="0"
              max="1000"
              step="0.1"
              required /></label
          ><label class="field"
            >碳水化合物（g）<input
              v-model.number="goal.carbs"
              type="number"
              min="0"
              max="1000"
              step="0.1"
              required /></label
          ><label class="field"
            >脂肪（g）<input
              v-model.number="goal.fat"
              type="number"
              min="0"
              max="1000"
              step="0.1"
              required
          /></label>
        </div>
        <p class="caption">
          同一生效日期更新该目标，其他日期保留历史。示例数值并非个体化建议。
        </p>
        <button class="button" :disabled="busy">保存生效日期目标</button>
      </form>
    </section>
  </div>
  <section class="card">
    <h2>近一年及未来 7 天目标历史</h2>
    <div v-if="!data.goals.length" class="empty">暂无目标</div>
    <div
      v-for="g in [...data.goals].sort((a, b) =>
        b.effectiveDate.localeCompare(a.effectiveDate),
      )"
      :key="g.id"
      class="list-row"
    >
      <div>
        <b>{{ g.effectiveDate }} 起生效</b>
        <p class="caption">
          {{ g.kcal }} kcal · 蛋白质 {{ g.protein }} g · 碳水 {{ g.carbs }} g ·
          脂肪 {{ g.fat }} g
        </p>
      </div>
      <button class="button ghost" @click="Object.assign(goal, g)">编辑</button>
    </div>
  </section>
  <section class="card">
    <h2>隐私与版本说明</h2>
    <p class="muted">
      当前使用服务端账户与接口。退出会清除本机会话，但不会删除服务端记录；请在可信设备和 HTTPS 环境使用。
    </p>
    <p class="caption">
      当前后端地址：{{ serverBase }}（退出登录后可在登录页修改服务器地址）
    </p>
    <p class="caption">
      在「AI 分析」页授权后可生成报告，也可随时撤回授权。报告统计与正文由服务端生成，
      模型只接收选择预设建议与推荐所需的统计摘要和基础档案。
    </p>
  </section>
</template>
