// Standalone: node browser_verify.mjs --check (Edge only) or --run-real (after environment approval).
// No request interception, service management, saved browser state, tracing, or credential output.
import { randomBytes } from 'node:crypto';
import { writeFile } from 'node:fs/promises';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';

const APP = 'http://127.0.0.1:15173';
const API = '/api/v1';
const HEADINGS = ['数据概况', '训练执行', '营养摄入', '体重趋势', '可采取的调整'];
const PNG = new URL('./browser-success.png', import.meta.url);
const EVIDENCE = new URL('./browser-evidence.json', import.meta.url);
const require = createRequire(new URL('../../../frontend/package.json', import.meta.url));
// Playwright diagnostics can print arguments to fill(); do not enable them.
delete process.env.DEBUG;
delete process.env.PWDEBUG;

const evidence = { app: APP, browser: 'Microsoft Edge (headless)', outcome: 'failed', checks: {}, generation: {} };
let phase = 'launch';
let browser;
class VerificationError extends Error {}
function check(condition, message) {
  if (!condition) throw new VerificationError(message);
}
const dateShift = (date, days) => new Date(Date.parse(`${date}T00:00:00Z`) + days * 86_400_000).toISOString().slice(0, 10);
const canonical = value => value?.replace(/\s+/g, ' ').trim() ?? '';
const numberNear = (value, expected) => typeof value === 'number' && Math.abs(value - expected) < 0.001;
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));
const endpoint = (response, method, path) => response.request().method() === method
  && new URL(response.url()).origin === APP && new URL(response.url()).pathname === API + path;
const modelLabel = value => typeof value === 'string' && /^[a-zA-Z0-9_./:-]{1,64}$/.test(value) && !/^eyJ/.test(value) ? value : null;

async function seed(page, records) {
  return page.evaluate(async records => {
    // Auth stays in the browser. Only synthetic counts/numerics or a fixed error stage leave it.
    const token = JSON.parse(sessionStorage.getItem('ftdms.remote.v1.session'))?.token;
    let stage = 'authenticated session';
    if (!token) return { error: stage };
    let HTTP, code;
    async function api(method, path, body) {
      HTTP = code = undefined;
      const response = await fetch('/api/v1' + path, {
        method,
        signal: AbortSignal.timeout(12_000),
        headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' },
        ...(body === undefined ? {} : { body: JSON.stringify(body) }),
      });
      HTTP = response.status;
      const result = await response.json();
      code = typeof result?.code === 'number' ? result.code : undefined;
      if (!response.ok || code !== 0) throw Error();
      return result.data;
    }
    try {
      stage = 'seed body records';
      for (const [recordDate, weightKg] of records) await api('PUT', '/body-records', { recordDate, weightKg });
      stage = 'read exercise catalog';
      const exerciseId = (await api('GET', '/exercises?page=1&size=100')).list[0]?.id;
      let workouts = 0;
      if (exerciseId != null) {
        const [oldest, middle] = records.map(([date]) => date);
        stage = 'seed exercise plan';
        const { id: planId } = await api('POST', '/plans', {
          plannedDate: oldest,
          title: '合成验收训练',
          items: [{ exerciseId, targetSets: 1, targetReps: 8, targetWeightKg: 20 }],
        });
        stage = 'seed workouts';
        const sets = [{ exerciseId, setNo: 1, weightKg: 20, reps: 8 }];
        await api('POST', '/workouts', { planId, performedAt: `${oldest} 08:00:00`, sets });
        await api('POST', '/workouts', { performedAt: `${middle} 08:00:00`, sets });
        stage = 'complete synthetic exercise plan';
        await api('POST', `/plans/${planId}/status`, { status: 'COMPLETED' });
        workouts = 2;
      }
      stage = 'read food catalog';
      const foodId = (await api('GET', '/foods?page=1&size=100')).list.find(food => food.kcalPer100g > 0)?.id;
      let dailyKcal = null;
      if (foodId != null) {
        stage = 'seed diets';
        for (const [recordDate] of records) {
          const result = await api('POST', '/diets', { recordDate, meal: 'LUNCH', foodId, grams: 100 });
          const kcal = Number(result.snapshotKcal);
          if (!Number.isFinite(kcal) || (dailyKcal !== null && dailyKcal !== kcal)) throw Error();
          dailyKcal = kcal;
        }
      }
      return { weightDays: records.length, workouts, dailyKcal };
    } catch {
      return { error: stage, HTTP, code };
    }
  }, records);
}

async function readEnvelope(response, label) {
  check(response, `${label} response was not observed`);
  const body = await response.json().catch(() => null);
  check(response.ok() && body?.code === 0, `${label} did not return HTTP/API success`);
  return body.data;
}

function verifySummary(detail, seeded) {
  const summary = detail?.summaryJson;
  check(detail?.periodDays === 7 && detail.validDays === 3, 'detail period or valid days differs from the selected fixture');
  check(typeof detail.periodStart === 'string' && typeof detail.periodEnd === 'string'
    && detail.periodStart === dateShift(detail.periodEnd, -6), 'detail period boundaries are inconsistent');
  check(summary?.periodDays === 7 && summary?.validDays === 3
    && summary.periodStart === detail.periodStart && summary.periodEnd === detail.periodEnd,
  'summary period differs from detail');
  check(summary?.weight?.validDays === 3 && numberNear(summary.weight.first, 73.4)
    && numberNear(summary.weight.last, 73.1) && numberNear(summary.weight.change, -0.3)
    && numberNear(summary.weight.sevenDayAvg, 73.23), 'summary weight metrics differ from synthetic input');
  check(summary?.training?.workoutCount === seeded.workouts && (seeded.workouts
    ? numberNear(summary.training.completionRate, 1) : summary.training.completionRate == null),
  'summary training metrics differ from synthetic input');
  check(seeded.dailyKcal === null ? summary?.intake?.avgKcal == null
    : numberNear(summary?.intake?.avgKcal, seeded.dailyKcal), 'summary intake differs from synthetic input');
  evidence.checks.summaryMatchesSeed = true;
}

async function verifyResultUI(result, expect, detail, seeded) {
  await expect(result).toBeVisible();
  const expectedBadge = detail.status === 'SUCCESS' ? '已生成' : '仅统计值';
  await expect(result.getByText(expectedBadge, { exact: true })).toBeVisible();
  await expect(result.getByText(/有效记录 3 天/).first()).toBeVisible();
  await expect(result.getByRole('heading', { name: '统计值核对' })).toBeVisible();
  const metrics = {
    '有效记录': '3天',
    '计划完成率': seeded.workouts ? '100%' : '—',
    '实际训练': `${seeded.workouts}次`,
    '日均已记录摄入': seeded.dailyKcal == null ? '—kcal' : `${seeded.dailyKcal.toFixed(0)}kcal`,
    '体重变化': '-0.3kg',
    '近七日体重均值': '73.2kg',
  };
  await expect(result.locator('.ai-metric')).toHaveCount(Object.keys(metrics).length);
  for (const [label, value] of Object.entries(metrics)) {
    const entry = result.locator('.ai-metric').filter({ hasText: label });
    await expect(entry.locator('.ai-metric-value')).toHaveText(value);
  }
  evidence.checks.renderedMetrics = metrics;
  if (detail.status !== 'SUCCESS') {
    await expect(result.getByText('本报告仅展示统计值，不提供模型调整建议。', { exact: true })).toBeVisible();
    return;
  }
  check(typeof detail.content === 'string' && detail.content.trim().length > 0, 'SUCCESS has no model content');
  const sections = await result.locator('.ai-sections article').evaluateAll(articles => articles.map(article => ({
    heading: article.querySelector('h3')?.textContent,
    body: article.querySelector('p')?.textContent,
  })));
  check(sections.length > 0 && sections.some(section => canonical(section.body).length > 0)
    && sections.every(section => canonical(detail.content).includes(canonical(section.body))),
  'model content is missing from the rendered body');
  evidence.checks.bodyRendered = true;
  evidence.checks.sectionCount = sections.length;
  evidence.checks.standardSectionsInOrder = sections.length === HEADINGS.length
    && sections.every((section, i) => section.heading === HEADINGS[i] && canonical(section.body));
  check(evidence.checks.standardSectionsInOrder, 'five report paragraphs must be in exact order');
  const copy = sections.map(section => canonical(section.body));
  const dates = copy[0].match(/\d{4}-\d{2}-\d{2}/g);
  check(dates?.length === 2 && dates[0] === detail.periodStart && dates[1] === detail.periodEnd
    && copy[0].includes('有效记录 3 天'), 'visible report states the wrong period or record coverage');
  check(seeded.workouts === 2 && /完成率\s*100%/.test(copy[1]) && /实际训练\s*2\s*次/.test(copy[1]),
    'visible report states the wrong completion rate or workout counts');
  check(copy[2].includes('饮食有记录 3 天') && copy[2].includes('不代表全天实际摄入')
    && !/严重不足|营养缺乏/.test(copy[2]) && copy[2].includes(`${seeded.dailyKcal} 千卡`),
    'visible report overclaims day intake or has wrong coverage or energy');
  check(/体重有记录\s*3\s*天/.test(copy[3]) && copy[3].includes('变化 -0.3 千克'), 'visible report states the wrong weight change');
  evidence.checks.visibleFactsVerified = true;
  evidence.checks.reportContentCharacters = detail.content.trim().length;
}

async function runReal(expect) {
  const page = await browser.newPage({ viewport: { width: 1450, height: 1060 }, timezoneId: 'Asia/Shanghai' });
  page.setDefaultTimeout(10_000);
  let pageErrors = 0;
  page.on('pageerror', () => { pageErrors++; });
  const account = `e2e_b_${randomBytes(5).toString('hex')}`;
  const secret = `Fx37${randomBytes(14).toString('hex')}`;
  phase = 'register and log in using Vue';
  await page.goto(APP, { waitUntil: 'domcontentloaded' });
  await expect(page.getByText('真实后端模式 · 服务端保存', { exact: true })).toBeVisible();
  await page.getByRole('button', { name: '还没有账户？注册' }).click();
  await page.getByLabel('用户名', { exact: true }).fill(account);
  await page.getByLabel('密码', { exact: true }).fill(secret);
  await page.getByLabel('确认密码', { exact: true }).fill(secret);
  await page.getByRole('button', { name: '注册并登录', exact: true }).click();
  await expect(page.getByText('真实后端模式 · JWT 认证 · 数据由服务器保存', { exact: true })).toBeVisible({ timeout: 25_000 });
  evidence.checks.guiRegistrationAndLogin = true;

  phase = 'seed synthetic records over real same-origin API';
  const today = new Intl.DateTimeFormat('sv-SE', {
    timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit',
  }).format(new Date());
  const records = [[dateShift(today, -3), 73.4], [dateShift(today, -2), 73.2], [dateShift(today, -1), 73.1]];
  const seeded = await seed(page, records);
  // By design seed() returns only fixed-stage strings and numbers, never credentials or bodies.
  evidence.seed = seeded;
  check(!seeded.error, 'synthetic setup failed; see safe seed stage/status in JSON');
  evidence.seed.days = records.map(([date]) => date);

  phase = 'open AI and verify pre-consent gate';
  await page.getByRole('navigation', { name: '主导航', exact: true }).getByRole('link', { name: 'AI', exact: true }).click();
  await expect(page.getByRole('heading', { name: '把记录，读成一句话。' })).toBeVisible();
  await expect(page.getByText('还没有报告。开启授权后生成第一份分析。', { exact: true })).toBeVisible();
  const result = page.locator('section.card[aria-live="polite"]');
  const history = page.locator('section.card').filter({ has: page.getByRole('heading', { name: '历史报告', exact: true }) });
  const generate = page.getByRole('button', { name: '生成分析报告', exact: true });
  await expect(page.getByText('未授权', { exact: true })).toBeVisible();
  await expect(generate).toBeDisabled();
  evidence.checks.unauthorizedButtonDisabled = true;

  phase = 'grant scope from actual Vue page';
  const grant = page.waitForResponse(response => endpoint(response, 'POST', '/ai/consent')).catch(() => null);
  await page.getByRole('button', { name: '开启 AI 分析授权', exact: true }).click();
  const consent = await readEnvelope(await grant, 'consent');
  check(consent?.granted === true && consent?.scope === 'BODY_DIET_TRAINING_30D', 'consent scope was not confirmed by server');
  await expect(page.getByText('已授权', { exact: true })).toBeVisible();
  await expect(generate).toBeEnabled();
  evidence.checks.consentGranted = true;
  const sevenDays = page.getByRole('button', { name: '7 天', exact: true });
  const thirtyDays = page.getByRole('button', { name: '30 天', exact: true });
  await thirtyDays.click();
  await expect(thirtyDays).toHaveAttribute('aria-pressed', 'true');
  await sevenDays.click();
  await expect(sevenDays).toHaveAttribute('aria-pressed', 'true');
  evidence.checks.periodSelection = true;

  phase = 'generate in Vue without interception';
  const alert = page.locator('main [role="alert"]');
  let submissionCount = 0;
  page.on('request', request => {
    if (request.method() === 'POST' && new URL(request.url()).pathname === `${API}/ai/reports`) submissionCount++;
  });
  const postResponse = page.waitForResponse(response => endpoint(response, 'POST', '/ai/reports'), { timeout: 91_000 })
    .then(async response => ({ http: response.status(), envelope: await response.json().catch(() => null) }), () => null);
  const start = performance.now();
  await generate.click();
  await expect(result.or(alert).first()).toBeVisible({ timeout: 88_000 });
  check(submissionCount === 1, 'single click must not send duplicate report submissions');
  evidence.generation.singleSubmission = true;
  evidence.generation.uiElapsedMs = Math.round(performance.now() - start);
  const direct = await result.isVisible();
  const timeout = !direct && /接口请求超时/.test(await alert.innerText());
  const post = await postResponse;
  evidence.generation.httpStatus = post?.http ?? null;
  evidence.generation.apiCode = typeof post?.envelope?.code === 'number' ? post.envelope.code : null;
  evidence.generation.directResult = direct;
  evidence.generation.browserTimedOut = timeout;
  if (direct) {
    await expect(page.getByText('最近 7 天的报告已生成并保存，可在历史中回看。', { exact: true })).toBeVisible();
    check(post?.envelope?.code === 0 && post.envelope.data?.id != null, 'direct rendering did not correspond to a successful G4 response');
    check(['SUCCESS', 'DEGRADED'].includes(post.envelope.data.status), 'generation returned an unrecognized model outcome');
    await expect(history.getByRole('button', { name: '查看', exact: true })).toBeVisible();
    phase = 'verify immediately rendered result';
    await verifyResultUI(result, expect, post.envelope.data, seeded);
    evidence.checks.initialResultVerified = true;
  } else {
    check(timeout, 'generation displayed a non-timeout error');
  }

  phase = 'reload and reopen saved report from Vue history';
  const viewReport = history.getByRole('button', { name: '查看', exact: true });
  const deadline = performance.now() + (timeout ? 77_000 : 15_000);
  do {
    await page.reload({ waitUntil: 'domcontentloaded' });
    await expect(history.getByText(/共 \d+ 份/)).toBeVisible({ timeout: 20_000 });
    if (await viewReport.isVisible()) break;
    if (!timeout) break;
    await sleep(4_000);
  } while (performance.now() < deadline);
  await expect(viewReport).toHaveCount(1);
  await expect(history.getByText('共 1 份', { exact: true })).toBeVisible();
  check(!(await result.isVisible()), 'reload did not clear the displayed result before history read');
  const detailRequest = page.waitForResponse(response => response.request().method() === 'GET'
    && new URL(response.url()).origin === APP && /^\/api\/v1\/ai\/reports\/\d+$/.test(new URL(response.url()).pathname)).catch(() => null);
  await viewReport.click();
  const detail = await readEnvelope(await detailRequest, 'history detail');
  check(['SUCCESS', 'DEGRADED'].includes(detail?.status), 'history detail has no recognized model outcome');
  if (direct) {
    check(detail.id === post.envelope.data.id && detail.status === post.envelope.data.status
      && detail.content === post.envelope.data.content, 'history did not return the same generated report');
  }
  evidence.generation.report = {
    status: detail.status,
    modelName: modelLabel(detail.modelName),
    modelVersion: modelLabel(detail.modelVersion),
    periodStart: /^\d{4}-\d{2}-\d{2}$/.test(detail.periodStart) ? detail.periodStart : null,
    periodEnd: /^\d{4}-\d{2}-\d{2}$/.test(detail.periodEnd) ? detail.periodEnd : null,
    backendNoticeRecommendsCheckingMetrics: typeof detail.notice === 'string' && detail.notice.includes('以统计值为准'),
  };
  evidence.checks.historyReopenedAfterReload = true;

  phase = 'verify server summary and rendered model output';
  verifySummary(detail, seeded);
  await verifyResultUI(result, expect, detail, seeded);
  evidence.checks.pageErrors = pageErrors;
  check(pageErrors === 0, 'browser reported uncaught page errors');
  evidence.outcome = detail.status === 'SUCCESS'
    ? (direct ? 'success' : 'ui-timeout-report-recovered') : (direct ? 'degraded' : 'ui-timeout-degraded');

  if (detail.status === 'SUCCESS') {
    phase = 'capture successful report and history without credentials';
    const rendered = await page.locator('body').innerText();
    check(!rendered.includes(secret) && !/eyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_-]{8,}/.test(rendered),
      'page contains a password or token-like string; screenshot withheld');
    await page.screenshot({ path: fileURLToPath(PNG), fullPage: true, animations: 'disabled', mask: [page.locator('.topbar a')] });
    evidence.screenshot = 'browser-success.png';
  }
}

const args = process.argv.slice(2);
if (args.length !== 1 || !['--check', '--run-real'].includes(args[0])) {
  console.error('Usage: node browser_verify.mjs --check | --run-real');
  process.exitCode = 2;
} else {
  const run = args[0] === '--run-real';
  try {
    const { chromium, expect } = require('@playwright/test');
    browser = await chromium.launch({ channel: 'msedge', headless: true, args: [
      '--disable-background-networking', '--disable-sync', '--no-proxy-server', '--no-first-run',
    ] });
    if (run) {
      evidence.startedAt = new Date().toISOString();
      await runReal(expect);
      if (evidence.outcome !== 'success') process.exitCode = 1;
    } else {
      const page = await browser.newPage();
      check(page.url() === 'about:blank', 'offline smoke page is not blank');
      console.log('Offline smoke passed: local Playwright launched installed Edge; no application requests.');
    }
  } catch (cause) {
    evidence.outcome = 'failed';
    evidence.failure = { phase, reason: cause instanceof VerificationError ? cause.message : 'Playwright, filesystem, or runtime validation failed' };
    // Do not print original exceptions, console logs, action strings, network bodies, or headers.
    console.error(`Verification failed at: ${phase}. ${evidence.failure.reason}`);
    process.exitCode = 1;
  } finally {
    await browser?.close().catch(() => {});
    if (run) {
      evidence.finishedAt = new Date().toISOString();
      try {
        await writeFile(EVIDENCE, `${JSON.stringify(evidence, null, 2)}\n`, 'utf8');
        console.log(`Browser outcome: ${evidence.outcome}. See browser-evidence.json.`);
      } catch {
        console.error('Could not save browser evidence.');
        process.exitCode = 1;
      }
    }
  }
}
