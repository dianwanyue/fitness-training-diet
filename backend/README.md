# FTDMS 后端服务（数据层与后端核心）

## 2026-12-14 部署变更

新增 revoked_token 表。若 SQL_INIT_MODE=never，请先执行 db/schema.sql 中该表的建表语句。CORS_ALLOWED_ORIGINS 使用逗号分隔的完整来源，覆盖默认列表。Android 调试端需保留 http://localhost。详见[走查回归与升级说明](../docs/测试/2026-12-14_代码走查回归.md)。

健身训练与饮食管理系统（FTDMS）的后端实现，Spring Boot 3.3 + Spring Data JPA + Spring Security(JWT) + MySQL 5.7+（验收环境 8.4）。
本目录交付**数据层、后端核心与 AI 分析接口**：账户鉴权、每日目标、训练计划与记录、饮食记录、身体数据、统计分析、AI 授权与报告、后台管理。
AI 分析（G 族）由后端按 F 族口径生成 DS15 摘要和五段报告正文；本地模型只能按 JSON Schema 选择一个当次允许的建议 ID，不生成展示事实。模型不可用、超时或返回非法建议时降级为 `DEGRADED`，仅保留统计值；旧版未核实正文也不再显示。

## 快速开始

### 方式一：零依赖试跑（内置 H2，适合先看效果）

```bash
cd backend
mvn spring-boot:run -Dspring-boot.run.profiles=h2
```

启动后访问 <http://localhost:8080/api/v1/exercises> 应返回 401（未带令牌即为正常）。
H2 数据文件位于 `backend/data/ftdms.mv.db`，删除该目录即可重置。演示管理员 `admin / Admin@12345`。

AI 分析支持两种模式，默认由 `app.ai.mode` / `AI_MODE` 决定（`local` 或 `api`），运行期可由管理员通过 `PUT /api/v1/ai/settings {"mode":"local|api"}` 或 App「AI 分析」页按钮热切换，无需重启：

- 本地模式：Ollama（`http://127.0.0.1:11434`，模型 `qwen3:4b-instruct-2507-q4_K_M`）；
- API 模式：OpenAI Chat Completions 兼容接口，默认阿里云百炼 `https://dashscope.aliyuncs.com/compatible-mode/v1` + `qwen-plus`，密钥仅通过环境变量 `AI_API_KEY` 注入。

```bash
AI_MODE=api AI_API_KEY=<阿里云百炼密钥> \
AI_API_BASE_URL=https://dashscope.aliyuncs.com/compatible-mode/v1 AI_API_MODEL=qwen-plus \
mvn spring-boot:run -Dspring-boot.run.profiles=h2
```

未启动/不可达模型时 G4 仍返回 200，但报告状态为 `DEGRADED`、仅保留统计值；`AI_ENABLED=false` 可强制走降级路径，用于演示与测试。设置查询接口 `GET /api/v1/ai/settings` 对所有登录用户可读，响应不含密钥；修改仅 ADMIN 可用。

### 方式二：连接 MySQL（正式运行）

```bash
# 1) 准备数据库（任选其一）
docker compose up -d                       # 自动建库、建表、灌入种子数据
# 或手工：
mysql -uroot -p -e "CREATE DATABASE fitness_db DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;"
mysql -uroot -p -e "CREATE USER 'fitness_app'@'%' IDENTIFIED BY 'fitness_app_pwd'; GRANT ALL ON fitness_db.* TO 'fitness_app'@'%';"

# 2) 启动（表结构与种子数据由应用自动初始化）
mvn spring-boot:run
```

默认连接 `127.0.0.1:3306/fitness_db`，账号 `fitness_app / fitness_app_pwd`。建表脚本使用 `utf8mb4_unicode_ci`，MySQL 5.7 与 8.x 均可直接执行（已在 5.7.44、8.0.46、8.4.13 上验证；8.4.13 的重装与 12 项验收记录见 [MySQL 8.4.13 重装与验收](../docs/部署/2026-12-12_MySQL8.4重装与验收.md)，8.0.46 见 [MySQL 本地部署与验收](../docs/部署/2026-11-22_MySQL8.0本地部署与验收.md)）。
可用环境变量覆盖：`DB_URL`、`DB_USERNAME`、`DB_PASSWORD`、`JWT_SECRET`、`SERVER_PORT`。

### 方式三：打包后运行

```bash
mvn clean package            # 产物 target/ftdms-backend-1.0.0.jar
java -jar target/ftdms-backend-1.0.0.jar
```

## 目录结构

```text
backend/
├── pom.xml                        # 依赖与构建配置
├── API_CONTRACT.md                # 实际 Controller/DTO 联调契约
├── docker-compose.yml             # MySQL 8.4 一键起库（含建表脚本挂载）
├── 技术说明.docx                   # 交付文档：结构、部署、配置、调试
├── test/schema.sql                # M1 冻结的建表基线（历史留档，不参与运行）
└── src/
    ├── main/
    │   ├── java/com/g13/ftdms/
    │   │   ├── FtdmsApplication.java  # 启动类
    │   │   ├── common/                # 统一响应、错误码、异常、校验、日期、traceId
    │   │   ├── config/                # 安全、序列化、应用属性、启动引导
    │   │   ├── security/              # JWT 签发/解析、认证过滤器、令牌失效名单
    │   │   ├── controller/            # 接口层
    │   │   ├── service/               # 业务层
    │   │   ├── repository/            # 持久层（Spring Data JPA）
    │   │   ├── entity/                # 12 张表的实体映射
    │   │   └── dto/                   # 请求/响应载体（按接口族聚合）
    │   └── resources/                # application*.yml、db/*.sql
    └── test/java/                    # 纯函数测试、真实 Spring/H2 接口集成测试
```

## 接口一览

统一前缀 `/api/v1`，统一响应 `{code, message, data, timestamp, traceId}`。

| 族 | 内容 | 端点 |
| --- | --- | --- |
| A 账户 | 注册、登录、登出、资料、改密 | `/auth/*`、`/users/me*` |
| B 目标 | 当前目标、设置、历史 | `/goals`、`/goals/current`、`/goals/history` |
| C 训练 | 动作库、计划新增/修改/状态、训练记录 | `/exercises`、`/plans*`、`/workouts*` |
| D 饮食 | 食物库、记录 CRUD、当日汇总 | `/foods*`、`/diets*` |
| E 身体 | 体重 upsert、列表、删除 | `/body-records*` |
| F 统计 | 完成率、摄入趋势、体重趋势 | `/stats/*` |
| G AI 分析 | 授权/撤回、报告生成/历史/详情/删除、模型服务设置与热切换 | `/ai/consent`、`/ai/reports*`、`/ai/settings`（G8 登录可读 / G9 仅 ADMIN） |
| H 管理 | 动作/食物维护、账户状态 | `/admin/*`（需 ADMIN） |

实际 Controller/DTO 的字段、分页、日期限制、响应封套、计划/训练记录关系与 AI 降级口径见 [联调契约](API_CONTRACT.md)。接口契约见 `docs/接口文档/健身训练与饮食管理系统_接口文档V1.6.docx`（8 族 45 个，G1–G9）。

> 业务错误通常仍返回 HTTP 200，调用方必须检查 `code`；不要仅依赖 HTTP 状态判断保存成功。注册不返回 token，需另调用登录。

## 测试与构建环境

**当前基线（2027-01-02 实测）**：`mvn test` **60/60 通过**（12 个测试类；36 项单元/纯组件 + 24 项 Spring/MockMvc 集成，含 `AiSettingsIntegrationTest` 1 项），JaCoCo 行覆盖 **87.1%**（1544/1773）、分支 **67.4%**（354/525）。以下 2026-11-22 的记录保留为历史快照。

```bash
mvn test
mvn package
```

集成测试使用独立的内存 H2 数据库 `api-integration`，不清空演示 profile 的文件数据库。测试覆盖真实 JWT、资源归属、提交后重新查询、日期规则、计划与实际记录关系及统计口径；AI 摘要构建与模型客户端另有用例，不依赖真实模型进程；不等价于 MySQL/Android 真机验收。

2026-11-22 增加 `AiApiIntegrationTest`：用独立内存库 + Mockito 替换模型客户端，在接口层验证 G1–G7（授权幂等/撤回、未授权 5001、区间非法 1001、不足 3 天 5003、成功五段正文、模型失败 DEGRADED、历史/详情/删除、跨账号 1004），并确认失败路径不落库。

2026-11-22 在 Windows / JDK 17.0.20 / Maven 3.9.16 下执行：**37 项自动化测试通过，0 失败、0 错误、0 跳过**（15 项 `ApiIntegrationTest`、4 项 `AiApiIntegrationTest`、5 项 `DateGuardTest`、5 项 `NutritionCalculatorTest`、3 项 `AiModelClientTest`、2 项 `AiSummaryBuilderTest`、3 项 `AiContentGuardTest`）。该数字不与历史 README 的 55 项手工自测混算。

2026-11-14 新增 AI 分析：G1–G3 授权/撤回、G4 生成、G5 历史、G6 详情、G7 删除；摘要≤8 KB、有效记录<3 天返回 5003、模型不可用按 DEGRADED 落库、跨账号统一 1004。另将摄入克重越界从通用 1001 改为 4001，与接口文档错误码表一致。

推荐 JDK 21；编译目标仍为 Java 17。为兼容 JDK 23+（包括 IDEA JBR 25），已显式配置支持 JDK 25 的 Lombok 1.18.42 注解处理器，不依赖旧版 javac 自动发现行为。

## 约定

- 业务时区固定 `Asia/Shanghai`，日期一律 `yyyy-MM-dd`，时间 `yyyy-MM-dd HH:mm:ss`。
- 缺失数据不补零：无记录返回 `null` / `recorded=false`。
- 用户归属只认令牌，不接受请求里的 userId。
- 统计口径、校验规则与《接口文档》第 12 章、FAR 附录 E 保持一致。

## 更多

部署细节、配置项清单、常见问题排查见 [技术说明.docx](技术说明.docx)。
