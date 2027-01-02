import { computed, reactive, ref } from "vue";
import { createRemoteRepository, validateRange } from "./remoteRepository.js";

/**
 * 应用数据仓库：只连接真实后端服务，不再保留本地模拟数据分支。
 * 页面状态与接口调用统一经由此处，便于测试与账户切换时清理。
 */
export function createDataStore(options = {}) {
  const data = ref(null), user = ref(null), ready = ref(false), error = ref(null), busy = ref(false);
  const mode = ref("remote"), foods = ref([]), exercises = ref([]), fitnessPresets = ref([]), loading = ref(false);
  // A pending G4 belongs to its account, not to a mounted page or the current selection.
  const aiGenerations = reactive(new Map());
  const aiAccount = () => user.value ? user.value.id ?? user.value.username : null;
  const aiPendingPeriod = computed(() => aiGenerations.get(aiAccount()) ?? null);
  let generation = 0, revision = 0, reads = 0;
  let remote;
  function reset() {
    generation++; revision++;
    data.value = null; user.value = null; foods.value = []; exercises.value = []; fitnessPresets.value = [];
  }
  const repo = () => (remote ??= options.remoteRepository ?? createRemoteRepository({
    onUnauthorized(cause) { reset(); ready.value = true; error.value = cause.message; },
  }));
  function check(version) {
    if (version !== generation) throw new Error("账户已切换，已忽略旧请求，请重新加载");
  }
  function fail(cause, version) {
    if (version !== generation) return;
    error.value = cause instanceof Error ? cause.message : String(cause);
    if (cause.status === 401 || cause.code === 1002 || cause.code === 2002) {
      remote?.clear?.(); reset(); ready.value = true;
    }
  }
  async function operation(work) {
    if (busy.value) throw new Error("正在保存或加载，请稍后再试");
    busy.value = true; error.value = null;
    const version = generation;
    try { return await work(version); }
    catch (cause) { fail(cause, version); throw cause; }
    finally { busy.value = false; }
  }
  async function readCurrent(version) {
    const source = repo();
    const current = source.session();
    if (!current) { check(version); user.value = null; data.value = null; ready.value = true; return; }
    const result = await source.load();
    check(version);
    data.value = result.data; foods.value = result.foods; exercises.value = result.exercises;
    fitnessPresets.value = result.fitnessPresets || []; user.value = result.user;
    ready.value = true;
  }
  async function refresh() {
    return operation(async (version) => {
      revision++;
      try { await readCurrent(version); }
      catch (cause) { if (version === generation) { user.value = null; data.value = null; } throw cause; }
      finally { ready.value = true; }
    });
  }
  async function authenticate(method, username, password) {
    return operation(async (version) => {
      const source = repo();
      await source[method](username, password);
      if (version !== generation) {
        await source.logout();
        check(version);
      }
      try { await readCurrent(version); return user.value; }
      catch (cause) { if (version === generation) { user.value = null; data.value = null; } throw cause; }
    });
  }
  async function logout() {
    // Logout is cancellation, so it must work even while a write/login is busy.
    const source = repo(); reset(); ready.value = true; error.value = null;
    try { await source.logout(); }
    catch (cause) { error.value = `已清除本机会话；服务端登出未确认。${cause.message}`; throw cause; }
  }
  function requireData() {
    if (!user.value || !data.value) throw new Error("请先登录");
  }
  function mergeRange(result, from, to) {
    const next = { ...data.value };
    for (const field of ["plans", "workouts", "body", "diet"]) {
      if (result[field]) next[field] = [...next[field].filter((record) => record.date < from || record.date > to), ...result[field]];
    }
    if (result.goals) {
      const goals = new Map(next.goals.map((goal) => [goal.id, goal]));
      for (const goal of result.goals) goals.set(goal.id, goal);
      next.goals = [...goals.values()];
    }
    data.value = next;
  }
  async function loadRange(from, to) {
    validateRange(from, to); requireData();
    const version = generation, currentRevision = revision;
    reads++; loading.value = true;
    try {
      const result = await repo().loadRange(from, to);
      check(version);
      if (currentRevision === revision) mergeRange(result, from, to);
    } catch (cause) { fail(cause, version); throw cause; }
    finally { reads--; loading.value = reads > 0; }
  }
  async function getStats(from, to) {
    validateRange(from, to); requireData();
    const version = generation;
    try { const result = await repo().getStats(from, to); check(version); return result; }
    catch (cause) { fail(cause, version); throw cause; }
  }
  // AI 调用不占用全局 busy：生成可能耗时数十秒，期间仍允许浏览与记录。
  // 也只在认证类失败时写入全局错误，5001/5003 属于业务状态，由页面就地提示。
  async function aiRequest(work) {
    requireData();
    const version = generation;
    try {
      const result = await work(repo());
      check(version);
      return result;
    } catch (cause) {
      if (cause.status === 401 || cause.code === 1002 || cause.code === 2002) fail(cause, version);
      throw cause;
    }
  }
  async function generateAiReport(periodDays) {
    const account = aiAccount();
    if (account == null) return aiRequest((source) => source.generateAiReport(periodDays));
    if (aiGenerations.has(account)) throw new Error("已有报告正在生成，请勿重复提交");
    aiGenerations.set(account, periodDays);
    try { return await aiRequest((source) => source.generateAiReport(periodDays)); }
    finally { aiGenerations.delete(account); }
  }
  async function mutate(method, value, date) {
    return operation(async (version) => {
      requireData(); revision++;
      let result;
      try { result = method === "setPlanStatus"
        ? await repo().setPlanStatus(value.recordId, value.status)
        : await repo()[method](value); }
      catch (cause) {
        if (cause.partial && version === generation && user.value) {
          try {
            const records = await repo().loadRange(date, date);
            check(version);
            mergeRange(records, date, date);
          } catch { /* retain the explicit partial-success message */ }
        }
        throw cause;
      }
      check(version);
      // A confirmed write must not be presented as a failed write if the subsequent read fails.
      try {
        if (method === "saveProfile" || method === "saveGoal") await readCurrent(version);
        else { const records = await repo().loadRange(date, date); check(version); mergeRange(records, date, date); }
      } catch (cause) {
        throw Object.assign(new Error(`已保存到服务器，但重新读取失败；请刷新确认，不要重复提交。${cause.message}`),
          { partial: true, recordSaved: method === "saveWorkout", status: cause.status, code: cause.code, cause });
      }
      revision++;
      return result;
    });
  }
  async function saveFitnessGoal(goal) {
    return operation(async (version) => {
      requireData();
      const result = await repo().saveFitnessGoal(goal);
      check(version);
      await readCurrent(version);
      revision++;
      return result;
    });
  }
  async function createCustomFood(value) {
    return operation(async (version) => {
      requireData();
      const saved = await repo().saveCustomFood(value);
      check(version);
      foods.value = [...foods.value.filter((food) => String(food.id) !== String(saved.id)), saved];
      return saved;
    });
  }
  async function updateCustomFood(foodId, value) {
    return operation(async (version) => {
      requireData();
      const saved = await repo().updateCustomFood(foodId, value);
      check(version);
      foods.value = foods.value.map((food) => String(food.id) === String(saved.id) ? saved : food);
      return saved;
    });
  }
  async function deleteCustomFood(foodId) {
    return operation(async (version) => {
      requireData();
      await repo().deleteCustomFood(foodId);
      check(version);
      foods.value = foods.value.filter((food) => String(food.id) !== String(foodId));
    });
  }
  const recordDate = (collection, recordId) => {
    requireData();
    const record = data.value[collection].find((item) => item.id === recordId);
    if (!record) throw new Error("记录未加载，请刷新后重试");
    return record.date;
  };
  const store = {
    data, user, ready, error, busy, loading, mode, foods, exercises, fitnessPresets,
    refresh, loadRange, getStats, logout,
    login: (username, password) => authenticate("login", username, password),
    register: (username, password) => authenticate("register", username, password),
    saveFitnessGoal, createCustomFood, updateCustomFood, deleteCustomFood,
    // G 族：AI 分析
    aiConsent: () => aiRequest((source) => source.aiConsent()),
    grantAiConsent: (scope) => aiRequest((source) => source.grantAiConsent(scope)),
    revokeAiConsent: () => aiRequest((source) => source.revokeAiConsent()),
    aiPendingPeriod, generateAiReport,
    listAiReports: (page, size) => aiRequest((source) => source.listAiReports(page, size)),
    getAiReport: (reportId) => aiRequest((source) => source.getAiReport(reportId)),
    deleteAiReport: (reportId) => aiRequest((source) => source.deleteAiReport(reportId)),
    saveProfile: (value) => mutate("saveProfile", value),
    saveGoal: (value) => mutate("saveGoal", value),
    savePlan: (value) => mutate("savePlan", value, value.date),
    setPlanStatus: (recordId, status) => {
      const date = recordDate("plans", recordId);
      return mutate("setPlanStatus", { recordId, status }, date);
    },
    saveWorkout: (value) => mutate("saveWorkout", value, value.date),
    saveDiet: (value) => mutate("saveDiet", value, value.date),
    deleteDiet: (recordId) => {
      const date = recordDate("diet", recordId);
      return mutate("deleteDiet", recordId, date);
    },
    saveBody: (value) => mutate("saveBody", value, value.date),
    deleteBody: (recordId) => {
      const date = recordDate("body", recordId);
      return mutate("deleteBody", recordId, date);
    },
  };
  return store;
}

const store = createDataStore();
export function useData() { return store; }
