<script setup>
import { ref, reactive, computed, watch } from "vue";
import { useData } from "../lib/useData.js";
import { today, nutrition, totals, isBusinessDate } from "../lib/domain.js";
const { data, busy, foods, loadRange, saveDiet, deleteDiet, createCustomFood, updateCustomFood, deleteCustomFood } = useData();
const loading = ref(false);
let loadVersion = 0;
const date = ref(today()),
  meal = ref("早餐"),
  query = ref(""),
  foodId = ref(foods.value[0]?.id || ""),
  grams = ref(100);
const message = ref(""),
  error = ref(""),
  editing = ref(null),
  deleting = ref(null);
const customDeleting = ref(null), customBusy = ref(false), customError = ref(""), showCustomForm = ref(false), customEditingId = ref(null);
const customForm = reactive({ name: "", brand: "", kcal: 100, protein: 10, carbs: 10, fat: 3, state: "熟", source: "" });
const meals = ["早餐", "午餐", "晚餐", "加餐"];
const matches = computed(() =>
  foods.value.filter((x) => x.name.includes(query.value.trim())),
);
watch(matches, (list) => {
  if (!editing.value && !list.some((x) => x.id === foodId.value))
    foodId.value = list[0]?.id || "";
});
const selected = computed(() => foods.value.find((x) => x.id === foodId.value));
const isCustomSelected = computed(() => selected.value && selected.value.isPublic === false);
const records = computed(() =>
  data.value.diet.filter((x) => x.date === date.value && x.meal === meal.value),
);
const dayTotal = computed(() =>
  totals(data.value.diet.filter((x) => x.date === date.value)),
);
const preview = computed(() => {
  if (editing.value)
    return Object.fromEntries(
      Object.entries(editing.value.snapshot).map(([k, v]) => [
        k,
        (v * Number(grams.value)) / editing.value.grams,
      ]),
    );
  const amount = Number(grams.value);
  return selected.value
    ? nutrition(
        selected.value,
        Number.isFinite(amount) && amount >= 0 ? amount : 0,
      )
    : { kcal: 0, protein: 0, carbs: 0, fat: 0 };
});
function reset() {
  editing.value = null;
  grams.value = 100;
  error.value = "";
}
function openCustomCreate() {
  customEditingId.value = null;
  Object.assign(customForm, { name: "", brand: "", kcal: 100, protein: 10, carbs: 10, fat: 3, state: "熟", source: "" });
  customError.value = "";
  showCustomForm.value = true;
}
function openCustomEdit(food) {
  customEditingId.value = food.id;
  Object.assign(customForm, {
    name: food.name, brand: food.brand || "", kcal: food.kcal, protein: food.protein,
    carbs: food.carbs, fat: food.fat, state: food.state, source: food.source,
  });
  customError.value = "";
  showCustomForm.value = true;
}
function closeCustomForm() {
  showCustomForm.value = false;
  customEditingId.value = null;
  customError.value = "";
}
function validCustom() {
  const text = customForm.name.trim(), source = customForm.source.trim();
  const nums = ["kcal", "protein", "carbs", "fat"].map((key) => Number(customForm[key]));
  if (!text || !source) return "请填写食物名称与数据来源（如包装标签或自测记录）";
  if (nums.some((value) => !Number.isFinite(value) || value < 0)) return "营养值须为不小于 0 的数字";
  if (nums[0] > 900) return "每 100 g 能量不能超过 900 kcal";
  if (nums.slice(1).some((value) => value > 100)) return "每 100 g 蛋白质、碳水、脂肪不能超过 100 g";
  return "";
}
async function saveCustom() {
  if (customBusy.value || busy.value) return;
  customError.value = validCustom();
  if (customError.value) return;
  customBusy.value = true;
  try {
    const payload = {
      name: customForm.name.trim(), brand: customForm.brand.trim(), kcal: Number(customForm.kcal),
      protein: Number(customForm.protein), carbs: Number(customForm.carbs), fat: Number(customForm.fat),
      state: customForm.state, source: customForm.source.trim(),
    };
    const saved = customEditingId.value
      ? await updateCustomFood(customEditingId.value, payload)
      : await createCustomFood(payload);
    query.value = saved.name;
    foodId.value = saved.id;
    message.value = customEditingId.value ? "自定义食物已更新" : "自定义食物已保存，可直接选择并添加到餐次";
    closeCustomForm();
  } catch (e) { customError.value = e.message || "自定义食物保存失败"; }
  finally { customBusy.value = false; }
}
async function removeCustom(food) {
  if (customBusy.value || busy.value) return;
  customBusy.value = true;
  customError.value = "";
  try {
    await deleteCustomFood(food.id);
    if (String(foodId.value) === String(food.id)) {
      foodId.value = matches.value[0]?.id || "";
    }
    if (String(customEditingId.value) === String(food.id)) closeCustomForm();
    customDeleting.value = null;
    message.value = "自定义食物已删除，历史饮食记录保留原营养快照";
  } catch (e) { customError.value = e.message || "删除失败，请稍后重试"; }
  finally { customBusy.value = false; }
}
function edit(record) {
  editing.value = JSON.parse(JSON.stringify(record));
  grams.value = record.grams;
  foodId.value = record.foodId;
  message.value = "";
  error.value = "";
}
async function save() {
  if (busy.value || loading.value) return;
  error.value = "";
  message.value = "";
  if (
    !isBusinessDate(date.value) ||
    !Number.isFinite(Number(grams.value)) ||
    Number(grams.value) < 1 ||
    Number(grams.value) > 2000 ||
    (!editing.value && !selected.value)
  ) {
    error.value = "请选择食物，克重须为 1–2000 g";
    return;
  }
  try {
    const old = editing.value;
    await saveDiet({
      id: old?.id,
      date: old?.date || date.value,
      meal: old?.meal || meal.value,
      foodId: old?.foodId || selected.value.id,
      grams: Number(grams.value),
    });
    reset();
    message.value = "饮食记录已保存，汇总已更新";
  } catch (e) {
    if (e?.partial) reset(); // The server confirmed the write; do not resubmit a create draft.
    error.value = e.message;
  }
}
async function remove(id) {
  error.value = "";
  message.value = "";
  try {
    await deleteDiet(id);
    if (editing.value?.id === id) reset();
    deleting.value = null;
    message.value = "记录已删除";
  } catch (e) {
    error.value = e.message;
  }
}
watch(date, async (value) => {
  const version = ++loadVersion;
  if (!isBusinessDate(value)) { loading.value = false; return; }
  loading.value = true;
  error.value = "";
  deleting.value = null;
  try { await loadRange(value, value); }
  catch (cause) { if (version === loadVersion) error.value = cause.message || "饮食记录加载失败，请重试。"; }
  finally { if (version === loadVersion) loading.value = false; }
}, { immediate: true });
</script>
<template>
  <div class="page-heading">
    <div>
      <p class="eyebrow">NOURISH YOUR DAY</p>
      <h1>好好吃饭，也好好记录。</h1>
      <p class="muted">按实际克重记录，营养只是估算，不必追求完美。</p>
    </div>
    <div class="field-group">
      <label class="field"
        >记录日期<input v-model="date" type="date" required @change="reset()"
      /></label>
      <small v-if="isBusinessDate(date)" class="date-echo" aria-hidden="true"
        >已选：{{ date }}</small
      >
    </div>
  </div>
  <div class="daily-totals">
    <div class="card">
      <small>当日能量</small>
      <div class="number">
        {{ dayTotal.kcal.toFixed(0) }}&nbsp;<small>kcal</small>
      </div>
    </div>
    <div class="card">
      <small>蛋白质</small>
      <div class="number">{{ dayTotal.protein.toFixed(1) }}&nbsp;<small>g</small></div>
    </div>
    <div class="card">
      <small>碳水</small>
      <div class="number">{{ dayTotal.carbs.toFixed(1) }}&nbsp;<small>g</small></div>
    </div>
    <div class="card">
      <small>脂肪</small>
      <div class="number">{{ dayTotal.fat.toFixed(1) }}&nbsp;<small>g</small></div>
    </div>
  </div>
  <div class="segmented meals" aria-label="餐次">
    <button
      v-for="m in meals"
      :key="m"
      :aria-pressed="meal === m"
      @click="
        meal = m;
        reset();
      "
    >
      {{ m }}
    </button>
  </div>
  <p class="caption">营养快照由服务端按录入时的食物数据计算；缺失日期不补零。</p>
  <p v-if="loading" role="status">正在加载当日饮食…</p>
  <p v-if="error" class="error" role="alert">{{ error }}</p>
  <p v-if="message" class="success" role="status">{{ message }}</p>
  <div class="grid-2">
    <section class="card">
      <div class="section-heading">
        <h2>{{ editing ? "修改摄入克重" : "添加一份食物" }}</h2>
        <button v-if="!editing" class="button ghost small" type="button" @click="openCustomCreate">＋ 自定义食物</button>
      </div>
      <div v-if="!editing && isCustomSelected" class="custom-tools">
        <span class="badge warm">我的自定义食物</span>
        <button class="button ghost small" type="button" @click="openCustomEdit(selected)">编辑</button>
        <button v-if="customDeleting === selected.id" class="button danger small" type="button" :disabled="customBusy" @click="removeCustom(selected)">确认删除</button>
        <button v-else class="button ghost small" type="button" @click="customDeleting = selected.id">删除</button>
        <button v-if="customDeleting === selected.id" class="button ghost small" type="button" @click="customDeleting = null">取消</button>
      </div>
      <p v-if="customError && !showCustomForm" class="error" role="alert">{{ customError }}</p>
      <form v-if="showCustomForm" class="stack custom-form" @submit.prevent="saveCustom">
        <h3>{{ customEditingId ? "编辑自定义食物" : "新增自定义食物" }}</h3>
        <p class="caption">填写每 100 g 营养值并注明来源；保存后仅本人可见、可用于饮食记录。</p>
        <div class="form-grid">
          <label class="field">名称<input v-model="customForm.name" type="text" maxlength="100" required placeholder="如：自制番茄鸡胸" /></label>
          <label class="field">品牌或规格（可选）<input v-model="customForm.brand" type="text" maxlength="100" placeholder="如：自制 / 某品牌" /></label>
          <label class="field">每 100 g 能量（kcal）<input v-model.number="customForm.kcal" type="number" min="0" max="900" step="0.1" required /></label>
          <label class="field">每 100 g 蛋白质（g）<input v-model.number="customForm.protein" type="number" min="0" max="100" step="0.1" required /></label>
          <label class="field">每 100 g 碳水（g）<input v-model.number="customForm.carbs" type="number" min="0" max="100" step="0.1" required /></label>
          <label class="field">每 100 g 脂肪（g）<input v-model.number="customForm.fat" type="number" min="0" max="100" step="0.1" required /></label>
          <label class="field">生熟状态<select v-model="customForm.state"><option>生</option><option>熟</option><option>品牌食品</option></select></label>
          <label class="field">数据来源<input v-model="customForm.source" type="text" maxlength="255" required placeholder="如：包装营养成分表 / 自测记录" /></label>
        </div>
        <p v-if="customError" class="error" role="alert">{{ customError }}</p>
        <div class="actions">
          <button class="button" type="submit" :disabled="customBusy || busy">{{ customBusy ? "保存中…" : "保存自定义食物" }}</button>
          <button class="button ghost" type="button" :disabled="customBusy" @click="closeCustomForm">取消</button>
        </div>
      </form>
      <form class="stack" @submit.prevent="save">
        <template v-if="!editing"
          ><label class="field"
            >搜索食物<input
              v-model="query"
              type="search"
              placeholder="如：米饭、鸡胸肉" /></label
          ><label class="field"
            >选择食物<select v-model="foodId" required>
              <option v-for="f in matches" :key="f.id" :value="f.id">
                {{ f.name }} · {{ f.state }}{{ f.isPublic === false ? "（自定义）" : "" }}
              </option>
            </select></label
          >
          <p v-if="!matches.length" class="empty">
            没有找到食物，请尝试其他关键词，或点击「＋ 自定义食物」添加。
          </p></template
        >
        <div v-if="selected || editing" class="food-info">
          <b
            >{{ editing?.foodName || selected?.name }} ·
            {{ editing?.state || selected?.state }}</b
          >
          <p class="caption">来源：{{ editing?.source || selected?.source }}</p>
          <p v-if="!editing" class="caption">
            每 100 g：{{ selected.kcal }} kcal · 蛋白质 {{ selected.protein }} g
            · 碳水 {{ selected.carbs }} g · 脂肪 {{ selected.fat }} g
          </p>
          <p v-else class="caption">
            按原记录营养快照等比例更新，不使用变更后的食物库数据。
          </p>
        </div>
        <label class="field"
          >实际摄入（g）<input
            v-model.number="grams"
            type="number"
            min="1"
            max="2000"
            step="0.1"
            required
            inputmode="decimal"
        /></label>
        <div class="preview">
          <b>本项计入 {{ preview.kcal.toFixed(0) }} kcal</b>
          <p class="caption">
            蛋白质 {{ preview.protein.toFixed(1) }} g · 碳水
            {{ preview.carbs.toFixed(1) }} g · 脂肪
            {{ preview.fat.toFixed(1) }} g
          </p>
        </div>
        <div class="actions">
          <button class="button" :disabled="busy || loading">
            {{
              busy ? "保存中…" : editing ? "保存修改" : "添加到" + meal
            }}</button
          ><button
            v-if="editing"
            type="button"
            class="button ghost"
            @click="reset"
          >
            取消编辑
          </button>
        </div>
      </form>
    </section>
    <section class="card">
      <div class="section-heading">
        <h2>{{ meal }}记录</h2>
        <span class="badge">{{ records.length }} 项</span>
      </div>
      <div v-if="!records.length" class="empty">
        这一餐还没有记录。<br />从一份食物开始吧。
      </div>
      <article v-for="r in records" :key="r.id" class="record">
        <div class="list-row">
          <div>
            <b>{{ r.foodName }}</b>
            <p class="caption">
              {{ r.state }} · {{ r.grams }} g ·
              {{ r.snapshot.kcal.toFixed(0) }} kcal
            </p>
            <small>{{ r.source }}</small>
          </div>
          <span class="badge">{{ r.meal }}</span>
        </div>
        <div v-if="deleting === r.id" class="actions">
          <span class="caption">确定删除这一项？</span
          ><button class="button danger" :disabled="busy || loading" @click="remove(r.id)">
            确认删除</button
          ><button class="button ghost" @click="deleting = null">保留</button>
        </div>
        <div v-else class="actions">
          <button class="button ghost" :disabled="busy || loading" @click="edit(r)">
            修改克重</button
          ><button
            class="button ghost"
            :disabled="busy || loading"
            @click="deleting = r.id"
          >
            删除
          </button>
        </div>
      </article>
      <p class="caption rule">
        保存的是录入时的营养快照；食物营养值以来源标注为准，个人自定义食物仅本人可见。
      </p>
    </section>
  </div>
</template>
<style scoped>
.meals {
  margin-bottom: 22px;
}
.food-info,
.preview {
  padding: 16px;
  background: #f3f6ee;
  border-radius: 10px;
  font-size: 13px;
}
.food-info p,
.preview p {
  margin: 8px 0 0;
}
.record {
  border-bottom: 1px solid var(--line);
  padding-bottom: 12px;
  margin-bottom: 14px;
}
.record .actions {
  margin-top: 2px;
}
.rule {
  margin-top: 20px;
}
.daily-totals {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 126px), 1fr));
  gap: 10px;
  margin-bottom: 16px;
}
.daily-totals .card {
  margin-bottom: 0;
  padding: 12px;
}
.daily-totals .number {
  white-space: nowrap;
  font-size: 22px;
}
.custom-tools {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  align-items: center;
  margin-bottom: 12px;
}
.custom-form {
  padding: 14px;
  border: 1px dashed var(--line);
  border-radius: 12px;
  margin-bottom: 16px;
  background: #fbfdfc;
}
.custom-form h3 {
  margin: 0;
  font-size: 15px;
}
.button.small {
  height: 32px;
  padding: 0 12px;
  font-size: 12px;
}
@media (max-width: 700px) {
  .daily-totals {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
