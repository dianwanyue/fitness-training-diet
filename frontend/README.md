# 循练 · FTDMS 移动端（Vue 3 + Capacitor）

Vue 3 + Vue Router + Vite + Axios + ECharts，移动优先，适配 320px 及以上屏幕。前端只连接真实 Spring Boot 服务端，不包含本地演示/模拟数据分支；服务端异常时直接提示错误，不会降级到本地假数据。

## 启动真实模式

要求 JDK 17+、Maven、Node.js >=22.12.0、pnpm 11.28.5。先启动后端，再启动前端（两个终端）：

```sh
# 终端一：H2 文件库，无需先安装 MySQL
cd backend
mvn spring-boot:run -Dspring-boot.run.profiles=h2

# 终端二：从仓库根目录开始
cd frontend
pnpm install --frozen-lockfile
pnpm dev
# http://127.0.0.1:5173
```

PowerShell 如不能正确解析 Maven 属性，可写 `mvn spring-boot:run '-Dspring-boot.run.profiles=h2'`。后端默认 8080，前端默认 5173。登录页注册或登录：用户名 4–20 位字母、数字、下划线；注册密码 8–32 位可见字符且包含字母与数字。注册后自动登录并进入健身目标引导（增肌 / 减脂减重 / 简单锻炼增强体质），选择后自动绑定对应入门预设计划；新账户没有预置健康记录或营养目标，可在「我的」中设置。

正式 MySQL 启动方式见 [后端说明](../backend/README.md)。不要同时启动两个进程占用 8080，H2 文件数据库也不能被两个后端同时打开。

### API 配置与部署

可将 [.env.example](.env.example) 复制为 `.env.local`，修改后重启 Vite：

| 配置 | 默认 | 用途 |
| --- | --- | --- |
| `VITE_API_BASE_URL` | `/api/v1` | Axios 完整接口前缀，**必须含 `/v1`** |
| `FTDMS_API_TARGET` | `http://127.0.0.1:8080` | Vite dev/preview 的 `/api` 代理目标，**不含 `/api/v1`**；用终端环境变量设置 |

`FTDMS_API_TARGET` 由 Vite 配置读取系统环境变量；例如 PowerShell：`$env:FTDMS_API_TARGET='http://127.0.0.1:8081'; pnpm dev`。不要将真实密钥放进 `VITE_*`，这些值会进入浏览器构建。

```sh
pnpm build
pnpm preview
```

`preview` 也代理 `/api`，可本地验证构建产物。正式部署发布 `dist`，使用同源 HTTPS 反向代理把 `/api/` 原样转发给后端（不移除 `/api/v1`）。Vite 代理不会随静态文件部署；不配置正式反向代理会导致 API 404。若用跨域绝对 API 地址，需部署方另行设置后端 CORS 与 HTTPS，当前开发默认使用同源代理。前端使用 hash 路由。Web 构建不生成 APK。

## 从源码构建 Android 调试 APK

需要 Node.js 22.12 或更高版本、pnpm 11.28.5、JDK 21 和 Android SDK Platform 35。让 `JAVA_HOME` 指向 JDK 21，并用 `ANDROID_HOME` 或 Android Studio 配置 SDK 路径。Gradle Wrapper 会使用 Gradle 8.11.1。Windows 下请使用只包含 ASCII 字符的检出路径。

在 `frontend/` 执行以下命令。

```powershell
pnpm install --frozen-lockfile
pnpm android:sync
cd android
.\gradlew.bat :app:assembleDebug
```

macOS / Linux 将最后一条命令改为 `./gradlew :app:assembleDebug`。生成的 APK 位于 `frontend/android/app/build/outputs/apk/debug/app-debug.apk`。如果使用 Android Studio，先运行 `pnpm android:sync`，再打开 `frontend/android/`。同步命令构建 Vue 页面，把 `dist` 复制到 Android，并生成插件配置。修改前端代码、API 地址或依赖后，重新同步再编译。

`frontend/.env.android` 与 `src/lib/http.js` 的内置默认均已固化为 `https://api.yikang666.top/api/v1`（Cloudflare Named Tunnel `ftdms-local` 转发到后端 `0.0.0.0:8080`），因此 Android 包默认无需填写地址。登录页底部「高级设置」可在设备上覆盖服务器地址（只填主机会自动补 `/api/v1`，仅接受 http/https，保存在 `localStorage` 的 `ftdms.remote.v2.baseUrl`，旧 `v1` 键自动清理），用于自建隧道、云服务器或局域网调试。debug 构建的明文白名单仅含 `127.0.0.1`、`10.0.2.2` 与当时局域网 IP（见 `debug_network_security_config.xml`）；release 禁止明文。`pnpm android:sync` 前仍可用命令行 `VITE_API_BASE_URL` 覆盖出厂默认。Web 构建继续使用同源 `/api/v1` 代理配置。

## 在模拟器运行 M5 调试 APK

从 [M5 调试版发布页](https://github.com/dianwanyue/fitness-training-diet/releases/tag/m5-android-debug-20261202) 下载 `ftdms-m5-debug.apk`。按上文启动 Spring Boot H2 服务，确认本机 `127.0.0.1:8080` 有响应。启动一个 Android 模拟器，然后在 APK 所在目录运行以下命令。

```sh
adb devices
adb -e reverse tcp:8080 tcp:8080
adb -e install -r ./ftdms-m5-debug.apk
```

在模拟器打开「循练」，选择真实后端模式注册或登录。`adb -e` 适用于只有一个已连接模拟器的环境，多台时使用 `adb -s` 指定设备。调试 APK 通过回环地址和 ADB 转发访问后端。2026-12-03 的 Android 15 模拟器检查共 11 项通过，真机和正式 HTTPS 部署仍待验收。[模拟器验收记录](<../docs/联调/2026-12-03_M5_Android模拟器验收记录.md>)

## 已接入页面

| 页面 | 真实接口与能力 |
| --- | --- |
| 登录/注册 | 后端注册、登录、JWT、过期/401 处理、服务端登出 |
| 今日 | 所选日期计划、营养快照、当日目标/体重、七日有效记录统计 |
| 训练 | 服务端动作库、计划增改/取消/完成、多动作多组实际记录、临时训练、近 366 日历史 |
| 饮食 | 服务端食物库及完整营养来源、餐次录入、克重修改、删除、服务端快照回读 |
| 体重 | 按日期 upsert、删除、近 366 日记录、30 日服务端趋势 |
| 统计 | 7/30 日及自定义范围、完成率、摄入/体重趋势、有效天数、可展开图表数据 |
| AI 分析 | 显式授权/撤回、7/30 天生成、服务端五段正文（含总体建议、健身视频推荐、饮食推荐、健身计划推荐）、统计值核对、历史分页、详情与删除；不提供模型切换入口或提示，5001/5003 就地提示 |
| 饮食管理 | 搜索公共/本人自定义食物、按餐次与克重记录、修改克重、删除；「＋ 自定义食物」新增/编辑/删除本人自定义食物（仅本人可见可用） |
| 账户与目标 | 认识与更换健身目标并绑定入门预设计划、个人资料、每日营养目标历史 |
| 我的 | 资料修改/出生日期清除、目标设置与历史、退出登录 |

保存后重新查询服务器，再发布页面数据；失败保留草稿。已确认写入但回读失败时明确提示「已保存，请刷新确认，不要重复提交」。顶部「刷新服务数据」用于主动重新连接/加载。

管理员业务页面（动作/食物/账户维护）和改密页面暂未交付；AI 模型服务切换仅在服务端管理页面 `http://<后端主机>:8080/admin/` 由管理员登录后操作，App 用户端不提供入口。最新调试包为 `D:/project/sport-deliverables/循练FTDMS_v1.0_debug_20270102.apk`（2027-01-02，含目标引导、自定义食物、清理后的正式界面）。按用户要求本次不做原生 Android 真机低版本覆盖；模拟器系统级复测待补，详见 `docs/审查/2027-01-02_评审整改与功能交付报告.md`。

## 数据、会话与业务边界

- JWT 放在当前标签页 `sessionStorage`，不保存密码；健康记录仅由服务端保存与展示，不写入本地存储。刷新可恢复标签页会话，关闭标签页后需要重新登录。会话存储仍可能被同源脚本读取，不是加密保险箱，请在可信设备及 HTTPS 环境使用。
- API 对 HTTP 状态和 `{code,message,data,traceId}` 同时检查，HTTP 200 不一定成功。401/1002 清会话和私有页面；403/业务错误/网络错误明确提示，不填入演示数据。
- 所有 ID、餐次、状态、DTO 的转换集中在远程仓储；权限、营养快照及权威统计由后端处理，前端不提交 `userId` 或营养计算结果。
- 日期口径为 `Asia/Shanghai`，查询区间最多 366 天。计划/饮食/体重/目标写入日期限制为今天前 365 天至未来 7 天；实际训练不能在未来。目标列表查询近 358 天至未来 7 天，并补入当前生效目标；不冒充无限历史。
- 营养预览是每 100 g × 克重 ÷ 100；真正保存的是服务端返回的实际摄入快照。修改克重沿用原快照比例，不读取变更后的食物库。后端未提供饮食历史来源/生熟快照字段，界面不会把当前食物来源伪称为历史来源。
- 计划和实际训练独立：「仅标记完成」不制造实际记录；「记录并完成」先保存记录再完成计划，是两个接口而非一个原子事务。如果第二步失败，关闭已保存草稿并只提示重试标记完成，避免重复记录。
- 完成率 = 已完成计划 / 未取消计划；无计划为 `null`。缺失摄入/体重为 `null`，不补零；平均值标注有效天数。七日均值窗口为所选区间结束日向前最多 7 天；区间体重均值是按后端有效记录点计算的展示指标，不伪称后端额外指标。
- 食物与动作分页完整加载；食物详情并发数有界。本版适用于课程小型公共库；大规模目录可进一步改为远程搜索和按需详情。
- AI 分析必须先在「AI 分析」页显式授权。报告事实由服务端从 DS15 统计摘要渲染；本地模型仅选择一项已审核的非医疗记录建议。日均已记录摄入不代表全天实际摄入。撤回后不再生成新报告，历史仍可查看与删除；旧自由正文不再展示。模型不可用、超时或返回非法建议时，页面显示 `DEGRADED`「仅统计值」；有效记录少于 3 天返回 5003。
- 仅报告生成 `POST /ai/reports` 使用 85 秒浏览器等待上限，给服务端默认 60 秒模型超时及数据读写留余量；其他 Axios 请求保持 15 秒。生产反向代理应为该路径保留足够读取时间，并不要自动重试 POST。

## 代码分层

```text
src/App.vue                   模式选择、登录、应用框架与全局刷新
src/views/                    七类业务页面，显式异步业务操作
src/lib/http.js               Axios、响应封套检查、业务/网络错误
src/lib/remoteRepository.js    JWT、真实 API、DTO 双向转换、服务端统计、AI G 族
src/lib/useData.js             共享状态、远程/演示隔离、保存后回读、旧请求保护
src/lib/domain.js              日期/营养/演示统计纯函数
src/lib/ai.js                  报告分节、状态文案、统计值核对、演示统计报告
src/components/TrendChart.vue 图表生命周期、无障碍文本数据表
```

实际 API 契约见 [后端联调契约](../backend/API_CONTRACT.md)。

## 自动测试

当前实测（2027-01-02 整改后）：`node --test tests/*.test.js` **58/58 通过**（5 个测试文件：ai 8、domain 8、remote 18、store 18、ai-view-state 6；已删除本地演示库及其 9 项测试、热切换 1 项测试）。真实后端集成 5 项已在 MySQL 与 H2 各复测 5/5 通过；产品界面 e2e 2 项通过（Playwright + Edge）。

```sh
pnpm test
pnpm build
# 无后端也可运行原有演示回归；真实后端套件默认跳过
pnpm test:e2e
# 先启动真实后端，再运行；不会跳过真实套件
pnpm test:integration
```

浏览器默认 Chromium，可 `pnpm exec playwright install chromium`；Windows 已安装 Edge 时可免下载：

```powershell
$env:PLAYWRIGHT_CHANNEL='msedge'
pnpm test:e2e
pnpm test:integration
```

Playwright 默认自动启动并关闭 `127.0.0.1:4179` 临时 Vite 服务；端口占用时失败，不复用未知进程。若要验证已构建的预览，可先启动 `pnpm preview --port 5173 --strictPort`，再显式设置 `$env:FTDMS_E2E_URL='http://127.0.0.1:5173'` 后运行同样测试；此时测试不另启服务。真实套件使用 `/api/v1` 代理请求真正的 Spring/H2 服务：正常流程不 mock；错误用例另行故障注入 HTTP200 业务失败、网络断开。测试会创建 `e2e*` 账户和记录，请只指向隔离开发/验收库，不能对真实用户生产库运行。报告/截图/trace 位于被 Git 忽略的 `test-results`。

验证结果与已知限制见 [本次联调记录](../docs/联调/2026-11-04_前后端联调记录.md)。本次本地 H2 + Edge 验证不等于 MySQL、所有浏览器、Android 真机或公网部署验收。
