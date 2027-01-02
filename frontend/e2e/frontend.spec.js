import { test, expect } from "@playwright/test";

// 产品界面基础检查：登录页响应式、注册表单与“无测试/演示入口”约束。
// 真实后端业务闭环见 integration.spec.js（需启动后端并以 FTDMS_LIVE_API=1 运行）。
test("login page is responsive and contains no test or demo entries", async ({ page }) => {
  const errors = [];
  page.on("pageerror", (error) => errors.push(error.message));
  await page.goto("/");
  await expect(page.getByRole("heading", { level: 1 })).toContainText("循着自己的节奏");
  await expect(page.getByText("循练 · 服务端账户")).toBeVisible();
  // 旧版本地演示/示例数据入口与提示必须全部移除
  await expect(page.getByRole("button", { name: /本地演示模式|体验示例数据/ })).toHaveCount(0);
  await expect(page.getByText(/本地模拟|联调版|demo1234/)).toHaveCount(0);
  await expect(page.locator("details.server-panel summary")).toBeVisible();
  for (const width of [320, 375, 430, 1280]) {
    await page.setViewportSize({ width, height: 844 });
    await expect(page.getByRole("heading", { level: 1 })).toBeVisible();
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true);
  }
  await page.setViewportSize({ width: 375, height: 844 });
  await page.screenshot({ path: "test-results/login-mobile.png", fullPage: true });
  expect(errors).toEqual([]);
});

test("register form requires confirmation and never offers a demo account", async ({ page }) => {
  await page.goto("/");
  await page.getByRole("button", { name: "还没有账户？注册", exact: true }).click();
  await expect(page.getByLabel("确认密码", { exact: true })).toBeVisible();
  await expect(page.getByRole("button", { name: "注册并登录", exact: true })).toBeVisible();
  await expect(page.getByPlaceholder("注册用 4–20 位字母、数字或下划线")).toBeVisible();
  await page.getByLabel("用户名", { exact: true }).fill("newuser01");
  await page.getByLabel("密码", { exact: true }).fill("Fitness2026a");
  await page.getByLabel("确认密码", { exact: true }).fill("Different2026");
  await page.getByRole("button", { name: "注册并登录", exact: true }).click();
  await expect(page.getByRole("alert")).toContainText("两次密码不一致");
});
