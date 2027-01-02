<script setup>
import { computed, ref, onMounted } from "vue";
import { useRouter } from "vue-router";
import { useData } from "./lib/useData.js";
import { getBaseUrl, setBaseUrl, resetBaseUrl } from "./lib/http.js";
const { user, ready, data, error, busy, refresh, login, register, logout, fitnessPresets, saveFitnessGoal } = useData();
const router = useRouter();
const mode = ref("login"), username = ref(""), password = ref(""), confirm = ref(""), message = ref(""), reloadVersion = ref(0);
const serverBase = ref(getBaseUrl()), serverInput = ref(""), serverMessage = ref("");
const goalBusy = ref(false), goalError = ref("");
const needsGoal = computed(() => !!(user.value && data.value && !data.value.profile?.fitnessGoal));
async function saveServer() {
  serverMessage.value = "";
  try {
    serverBase.value = setBaseUrl(serverInput.value);
    serverInput.value = "";
    await refresh().catch(() => {});
    serverMessage.value = `服务器地址已保存：${serverBase.value}`;
  } catch (cause) { serverMessage.value = cause.message || "服务器地址保存失败"; }
}
async function restoreServer() {
  serverMessage.value = "";
  serverBase.value = resetBaseUrl();
  serverInput.value = "";
  await refresh().catch(() => {});
  serverMessage.value = `已恢复默认地址：${serverBase.value}`;
}
async function reloadData() {
  message.value = "";
  try { await refresh(); reloadVersion.value++; }
  catch (cause) { message.value = cause.message; }
}
const links = [["/", "◈", "今日"], ["/training", "↗", "训练"], ["/diet", "◒", "饮食"], ["/ai", "✧", "AI"], ["/body", "◇", "体重"], ["/stats", "▥", "统计"], ["/profile", "○", "我的"]];
onMounted(() => refresh().catch(() => {}));
async function submit() {
  message.value = "";
  if (mode.value === "register" && password.value !== confirm.value) {
    message.value = "两次密码不一致"; return;
  }
  try {
    if (mode.value === "register") await register(username.value.trim(), password.value);
    else await login(username.value.trim(), password.value);
    password.value = ""; confirm.value = ""; await router.replace("/");
  } catch (cause) { message.value = cause.message || "操作失败，请重试"; }
}
async function chooseGoal(goal) {
  if (goalBusy.value) return;
  goalError.value = ""; goalBusy.value = true;
  try {
    await saveFitnessGoal(goal);
    await router.replace("/");
  } catch (cause) {
    goalError.value = cause.message || "目标保存失败，请稍后重试";
  } finally { goalBusy.value = false; }
}
async function exitAccount() {
  try { await logout(); await router.replace("/"); }
  catch (cause) { goalError.value = cause.message; }
}
</script>
<template>
  <a class="skip-link" href="#main">跳到主要内容</a>
  <div v-if="!ready" class="boot" role="status">正在准备你的记录空间…</div>
  <template v-else-if="!user">
    <main id="main" class="auth-layout">
      <section class="auth-story">
        <div class="brand-mark">循</div><p class="eyebrow">FTDMS / 每一天，都算数</p>
        <h1>循着自己的节奏，<br />练好每一天。</h1>
        <p>把训练、饮食与身体变化放在一起。<br />不必完美，记录就是开始。</p>
        <div class="story-orbit" aria-hidden="true"><span>MOVE</span><b>一点一滴<br />看见改变</b><span>NOURISH · REPEAT</span></div>
        <small>G13 · 健身训练与饮食管理</small>
      </section>
      <section class="auth-panel">
        <div class="badge">循练 · 服务端账户</div>
        <details v-if="!user" class="server-panel">
          <summary>服务器：{{ serverBase }}（已内置，无需填写）</summary>
          <form class="stack" @submit.prevent="saveServer">
            <label class="field">后端 API 地址（高级设置）
              <input v-model="serverInput" type="text" inputmode="url" autocomplete="off" spellcheck="false"
                placeholder="例如 https://api.yikang666.top/api/v1" />
            </label>
            <p class="caption">默认已内置公网地址 https://api.yikang666.top/api/v1；仅在自建或独立部署环境才需要修改。只填域名/主机时会自动补 /api/v1，保存后立即生效。</p>
            <p v-if="serverMessage" class="caption" role="status">{{ serverMessage }}</p>
            <div class="button-row">
              <button class="button" :disabled="busy || !serverInput.trim()">保存地址</button>
              <button type="button" class="button ghost" :disabled="busy" @click="restoreServer">恢复默认</button>
            </div>
          </form>
        </details>
        <h2>{{ mode === 'login' ? '欢迎回来' : '开始你的记录' }}</h2>
        <p class="muted">使用你的账户登录。记录由服务端保存；会话令牌仅保留在当前标签页，密码不会保存在浏览器中。</p>
        <form class="stack" @submit.prevent="submit()">
          <label class="field">用户名<input v-model="username" autocomplete="username" required
            :minlength="mode === 'register' ? 4 : 3"
            :maxlength="mode === 'register' ? 20 : 32"
            :pattern="mode === 'register' ? '[A-Za-z0-9_]{4,20}' : undefined"
            :placeholder="mode === 'register' ? '注册用 4–20 位字母、数字或下划线' : '请输入用户名'" /></label>
          <label class="field">密码<input v-model="password" type="password"
            :autocomplete="mode === 'login' ? 'current-password' : 'new-password'" required minlength="8"
            :maxlength="mode === 'register' ? 32 : 128"
            placeholder="8–32 位，注册须包含字母与数字" /></label>
          <label v-if="mode === 'register'" class="field">确认密码<input v-model="confirm" type="password" autocomplete="new-password" required minlength="8" /></label>
          <p v-if="message || error" class="error" role="alert">{{ message || error }}</p>
          <button class="button" :disabled="busy">{{ busy ? '处理中…' : mode === 'login' ? '登录' : '注册并登录' }}</button>
        </form>
        <button class="button ghost full" :disabled="busy" @click="mode = mode === 'login' ? 'register' : 'login'; message = '';">
          {{ mode === 'login' ? '还没有账户？注册' : '已有账户？返回登录' }}
        </button>
        <button v-if="error" class="button ghost" :disabled="busy" @click="refresh().catch(() => {})">重新连接 / 读取会话</button>
      </section>
    </main>
  </template>
  <main v-else-if="needsGoal" id="main" class="goal-onboarding">
    <header class="goal-header">
      <div class="brand-mark">循</div>
      <div>
        <p class="eyebrow">START WITH A GOAL</p>
        <h1>先定一个小目标，<br />我们为你配好入门计划。</h1>
        <p class="muted">{{ user.username }}，选择最接近你当前想法的目标。系统会立即绑定对应的入门训练计划，之后可随时在「我的」中更换。</p>
      </div>
      <button class="button ghost" type="button" @click="exitAccount">退出登录</button>
    </header>
    <p v-if="goalError" class="error" role="alert">{{ goalError }}</p>
    <p v-if="!fitnessPresets.length" class="empty">正在读取健身目标与入门计划…</p>
    <section class="goal-grid" aria-label="健身目标">
      <article v-for="preset in fitnessPresets" :key="preset.goal" class="card goal-card">
        <div class="section-heading">
          <h2>{{ preset.label }}</h2>
          <span class="badge">{{ preset.frequency }}</span>
        </div>
        <p class="muted">{{ preset.description }}</p>
        <div class="goal-plan">
          <b>{{ preset.planTitle }}</b>
          <p class="caption">{{ preset.planSummary }}</p>
        </div>
        <ul class="goal-sessions">
          <li v-for="session in preset.sessions" :key="session.title">
            <b>{{ session.title }}</b>
            <span class="caption">{{ session.items.map((item) => item.exerciseName).join("、") }}</span>
          </li>
        </ul>
        <p class="caption">{{ preset.guidance }}</p>
        <button class="button full" type="button" :disabled="goalBusy" @click="chooseGoal(preset.goal)">
          {{ goalBusy ? "正在绑定计划…" : "选择「" + preset.label + "」并生成计划" }}
        </button>
      </article>
    </section>
  </main>
  <div v-else class="app-layout">
    <aside class="sidebar">
      <RouterLink to="/" class="brand"><span class="brand-mark">循</span><span>循练<small>TRAIN · EAT · REPEAT</small></span></RouterLink>
      <nav aria-label="主导航"><RouterLink v-for="[path, icon, name] in links" :key="path" :to="path" :class="{ active: $route.path === path, ai: path === '/ai' }"><span aria-hidden="true">{{ icon }}</span>{{ name }}</RouterLink></nav>
      <div class="sidebar-note"><b>小小坚持，慢慢发生。</b><p>记录事实，而不是评价自己。</p><span>FTDMS · 循练</span></div>
    </aside>
    <div class="workspace">
      <header class="topbar"><span>你的健康记录空间</span><RouterLink to="/profile">{{ user.username }} <span aria-hidden="true">↗</span></RouterLink></header>
      <div class="connection-strip">已连接服务器 · 记录由服务器保存</div>
      <div class="actions"><button class="button ghost" :disabled="busy" @click="reloadData">刷新服务数据</button></div>
      <p v-if="message" class="error" role="alert">{{ message }}</p>
      <main id="main" tabindex="-1"><RouterView :key="user.username + ':' + reloadVersion" /></main>
      <footer class="disclaimer">循练仅用于个人记录，营养数据为估算，不构成医疗建议。</footer>
    </div>
    <nav class="bottom-nav" aria-label="移动端导航"><RouterLink v-for="[path, icon, name] in links" :key="path" :to="path" :class="{ active: $route.path === path, ai: path === '/ai' }"><span aria-hidden="true">{{ icon }}</span>{{ name }}</RouterLink></nav>
  </div>
</template>
<style scoped>
.goal-onboarding {
  max-width: 1120px;
  margin: 0 auto;
  padding: 28px 20px 56px;
}
.goal-header {
  display: flex;
  gap: 18px;
  align-items: flex-start;
  margin-bottom: 24px;
}
.goal-header > div { flex: 1; }
.goal-header h1 { margin: 6px 0 10px; font-size: 28px; line-height: 1.35; }
.goal-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(280px, 1fr));
  gap: 18px;
}
.goal-card { display: flex; flex-direction: column; gap: 10px; margin: 0; }
.goal-plan { background: #f3f6ee; border-radius: 10px; padding: 12px; }
.goal-plan p { margin: 6px 0 0; }
.goal-sessions { list-style: none; padding: 0; margin: 0; display: grid; gap: 8px; }
.goal-sessions li { display: grid; gap: 2px; padding-bottom: 8px; border-bottom: 1px dashed var(--line); }
.goal-sessions li:last-child { border-bottom: 0; padding-bottom: 0; }
.goal-card .button { margin-top: auto; }
@media (max-width: 640px) {
  .goal-header { flex-wrap: wrap; }
  .goal-header h1 { font-size: 23px; }
}
</style>
