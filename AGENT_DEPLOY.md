# FTDMS 后端 · Agent 快速部署指南

> 面向自动化运维 Agent / 其他 AI 编程助手的可执行手册。按「第 0 → 7 节」顺序执行，每步都给出**命令 → 期望输出 → 失败处理**。
> 人类阅读版见 [`docs/部署/健身训练与饮食管理系统_后端部署报告_V1.0.docx`](docs/部署/健身训练与饮食管理系统_后端部署报告_V1.0.docx)。
> 本文件**不含任何密钥/token**；敏感值（Cloudflare Tunnel token、账号口令等）由委托人单独提供。

---

## 0. 任务书（先读）

**目标**：在目标主机上部署 FTDMS（健身训练与饮食管理）后端，监听 `0.0.0.0:8080`；可选地经 Cloudflare Tunnel 暴露到固定公网入口 `https://api.yikang666.top/api/v1`，供 Android APK（默认即此地址）直接连接。

**关键事实（先回答常见疑问）**

- **换机器要不要重建数据库？**
  需要在该机器（或可访问的数据库主机）准备一个空的 MySQL 库 `fitness_db` 和一个应用账号；**不需要手工建表、不需要手灌种子数据**——后端首次启动会自动执行 `schema.sql`（13 张表：12 业务表 + `revoked_token`）与 `data.sql`（18 个动作、12 种食物），脚本幂等可重复执行。种子**不含用户账号**，账号通过 App/接口注册。
- 想保留旧机数据（如演示账号 `demo_ai`）：用 `mysqldump` 导出旧库 → 导入新库（见 3.4）。
- 完全不想装数据库只想看效果：用 `--spring.profiles.active=h2`（文件库，仅开发演示，不可验收/生产）。
- **是否必须用原 Cloudflare 账号？** 不是。共享现有隧道只需 token（无需登录 Cloudflare 账号）；也可用自己的 Cloudflare 账号/域名、纯局域网或公网云服务器，详见部署报告 6.8 与第 6 节。

**关键常量**

| 常量 | 值 |
| --- | --- |
| 后端 jar | `backend/target/ftdms-backend-1.0.0.jar`（约 53 MB，git 未跟踪，新克隆需构建或另行拷贝） |
| 后端端口 | `8080`（`0.0.0.0`，`SERVER_PORT` 可改，但共享隧道时不要改） |
| 健康探针 | `GET http://127.0.0.1:8080/api/v1/users/me` → 期望 **HTTP 401**，JSON `code=1002` |
| 接口规模 | 8 族 45 个（G1–G9，含 G8/G9 模型服务设置与热切换） |
| API 前缀 | `/api/v1`；统一响应 `{code,message,data,timestamp,traceId}`；业务错误常返回 HTTP 200，**必须检查 `code`** |
| 数据库 | MySQL 8.4（脚本兼容 5.7+）；库 `fitness_db`；脚本 `backend/src/main/resources/db/schema.sql`、`data.sql` |
| 默认开发凭据 | `fitness_app` / `fitness_app_pwd`（**仅本机开发；部署必须改**） |
| JWT | `JWT_SECRET` 必须 ≥ 32 字节随机串；有效期 `JWT_EXPIRE_SECONDS=7200` |
| CORS | 必须保留 `http://localhost`（手机 WebView 的 Origin；Capacitor `androidScheme=http`） |
| Ollama（AI 本地模式，可选） | `http://127.0.0.1:11434`，模型 `qwen3:4b-instruct-2507-q4_K_M` |
| 阿里云百炼（AI API 模式） | OpenAI 兼容入口 `https://dashscope.aliyuncs.com/compatible-mode/v1`，默认模型 `qwen-plus`；密钥由 `AI_API_KEY` 注入 |
| 公网入口（共享隧道） | `https://api.yikang666.top/api/v1`（隧道 `ftdms-local`；域名在 Cloudflare 托管） |
| 隧道出网要求 | 出站 TCP `7844` 可达 `region1.v2.argotunnel.com`、`region2.v2.argotunnel.com`（`--protocol http2`），以及 443 |

**执行前必须向委托人确认的输入（缺失时按默认分支执行）**

| 输入 | 取值 | 默认 |
| --- | --- | --- |
| 是否公网共享隧道 | `shared_tunnel` / `own_tunnel` / `lan_only` | `shared_tunnel`（需要 token 文件） |
| Token | 单独发送的 Cloudflare Tunnel token；只写入文件，**禁止打印/入库** | 无则跳过第 6 节并告知公网不可用 |
| 数据库 | 本机 MySQL / Docker / 远程 `DB_URL` | 本机 MySQL |
| 是否保留旧数据 | `fresh` / `migrate`（需旧库 dump） | `fresh` |
| AI 报告 | `need_ai=true/false` | `false`（不可用时 AI 自动降级，其余功能正常） |

**硬性安全约束（Agent 必须遵守）**

1. 不得把 token、真实密码、`JWT_SECRET` 写入仓库、日志、提交信息或汇报正文；最终汇报用占位符。
2. 不要把 `3306 / 8080 / 11434` 暴露到公网；公网只走 443（Cloudflare）或你自建的 Nginx 80/443。
3. 不修改 `.gitignore` 中已排除的 `cloudflared-token.txt`；不提交 `*.env`、`backend/target/`、`data/`。
4. 命令失败时先按「第 8 节 失败速查」处理；仍失败则停下并带完整报错回报，不要盲目重试或改数据库结构。

---

## 1. 预检（Preflight）

**Linux / macOS（bash）**

```bash
set -e
uname -a
java -version 2>&1 | head -3        # 需要 17 或更高（编译目标 17）
command -v curl && curl --version | head -1
command -v mysql || echo "NO_MYSQL_CLI"
command -v docker || echo "NO_DOCKER"
ss -lntp 2>/dev/null | grep -E ':(8080|3306)\b' || echo "PORTS_FREE"
# 共享隧道时（可放第 6 节前再测）
timeout 5 bash -c 'cat < /dev/null > /dev/tcp/region1.v2.argotunnel.com/7844' && echo "7844_OK" || echo "7844_BLOCKED"
```

**Windows（PowerShell）**

```powershell
java -version
curl.exe --version | Select-Object -First 1
Get-NetTCPConnection -State Listen -ErrorAction SilentlyContinue |
  Where-Object { $_.LocalPort -in 8080,3306 } | Select-Object LocalAddress,LocalPort
Test-NetConnection region1.v2.argotunnel.com -Port 7844 | Select-Object TcpTestSucceeded
```

**期望**：`java` 版本 ≥ 17；`8080`、`3306` 未被其他程序占用（3306 已被 MySQL 占用属正常）；若 7844 不通且走共享隧道 → 换网络（手机 USB 共享/热点）或改用云主机；校园网常封 7844。

**失败处理**：
- 无 Java → 安装 JDK 17/21（Linux：发行版包管理器；Windows：Temurin MSI），确认 `java -version`。
- 无 Maven 且仓库没有 jar → 先装 Maven 3.9+（或从发布物拷贝 jar）。
- 8080 被占用 → 结束占用进程，或临时用 `SERVER_PORT=18080` 仅做本机验证（共享隧道必须 8080）。

---

## 2. 获取部署物

```bash
# 在仓库根目录执行
ls -l backend/target/ftdms-backend-1.0.0.jar 2>/dev/null || echo "JAR_MISSING"
```

- **jar 存在** → 直接用。
- **jar 不存在（新克隆的仓库，target 被 gitignore）** → 构建：

```bash
cd backend
mvn -q -DskipTests package        # 产物 backend/target/ftdms-backend-1.0.0.jar
# 想跑回归测试：mvn test（后端 60 项，12 个测试类）
cd ..
```

- **仅走共享隧道时才需要** `cloudflared`：
  - Windows：仓库外准备 `cloudflared.exe`（经验版本 2026.12.2，如 `D:\DevEnv\tool\cloudflared\cloudflared.exe`）；
  - Linux：`cloudflared` 二进制放入 `PATH`（`cloudflared --version` 可用）。
  - 版本无需严格一致，能 `tunnel run --token` 即可。

**失败处理**：`mvn` 无法联网 → 换可用镜像/离线仓库；无法构建且无 jar → 让委托人提供 `ftdms-backend-1.0.0.jar`（约 53 MB）。

---

## 3. 准备数据库（新机器需要建库，不需要手工建表）

> 关键：**空库即可**；表结构与种子数据由应用启动时自动初始化（`SQL_INIT_MODE=always`，幂等）。
> `schema.sql` 使用 `CREATE TABLE IF NOT EXISTS`，`data.sql` 使用 `INSERT IGNORE`。

### 3.1 选一条路

**方式 A：Docker Compose（最快，机器有 Docker 即可）**

```bash
cd backend
# 生产/公网部署前请先把 docker-compose.yml 中 root_pwd_change_me / fitness_app_pwd 改成强密码，
# 并把端口映射改为 "127.0.0.1:3306:3306"（不对外暴露 3306）
docker compose up -d
docker compose ps                 # 等 db 状态 healthy（约 15–40 秒）
cd ..
```

> 该 compose 会起 `mysql:8.4`，自动建库 `fitness_db`、建 `fitness_app` 用户、并挂载 `schema.sql`/`data.sql` 完成建表与种子初始化。
> 如果 3306 已有本机 MySQL 占用，改用方式 B 或把宿主端口改成 `127.0.0.1:3307:3306` 并相应设置 `DB_URL`。

**方式 B：本机已装 MySQL（或新装 MySQL 8.x）**

```bash
# 安装参考：Ubuntu/Debian: sudo apt-get install -y mysql-server && sudo systemctl enable --now mysql
#           RHEL/Rocky:    sudo dnf install -y mysql-server && sudo systemctl enable --now mysqld
#           Windows:       使用 MySQL 8.4 MSI 或既有服务（如 MySQL84，默认 3306）
mysql -uroot -p <<'SQL'
CREATE DATABASE IF NOT EXISTS fitness_db
  CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE USER IF NOT EXISTS 'fitness_app'@'%' IDENTIFIED BY 'ChangeThis_StrongPwd!';
GRANT ALL PRIVILEGES ON fitness_db.* TO 'fitness_app'@'%';
FLUSH PRIVILEGES;
SQL
```

**方式 C：远程数据库**  
在已有 MySQL 上执行同样的建库/授权 SQL（仅允许后端主机 IP 访问 3306），部署时把 `DB_URL` 指向它即可，**本机无需安装 MySQL**。

### 3.2 验证库存在

```bash
mysql -h127.0.0.1 -ufitness_app -p -e "SELECT DATABASE(); SHOW TABLES;" fitness_db
```
- 刚建的空库：`SHOW TABLES` 为空（正常，启动后端后会出现 13 张表）；
- 若是导入过数据的库：应看到 13 张表。

### 3.3 首次启动自动初始化（无需手工执行 SQL）

后端默认 `SQL_INIT_MODE=always`：启动时自动建 13 张表并写入 18 动作 + 12 食物。启动后验证：

```bash
mysql -h127.0.0.1 -ufitness_app -p -N -e \
 "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='fitness_db';
  SELECT COUNT(*) FROM food; SELECT COUNT(*) FROM exercise;" fitness_db
# 期望依次输出：13 / 12 / 18
```

> 表名单：`user_account daily_goal exercise food training_plan plan_item workout_log workout_set diet_record body_record ai_consent ai_report revoked_token`。
> **注意**：默认 MySQL profile 不创建任何用户/管理员；账号通过 App 或 `POST /api/v1/auth/register` 注册（用户名 4–20 位字母/数字/下划线，密码 8–32 位且含字母和数字）。

### 3.4 迁移旧数据（仅 `migrate` 时需要）

```bash
# 旧机导出（把口令换成实际值；不要写进仓库）
mysqldump -h<旧机IP> -ufitness_app -p --default-character-set=utf8mb4 \
  --single-transaction --routines fitness_db > /tmp/fitness_db.sql
# 新机导入（先按 3.1 建好空库与账号）
mysql -h127.0.0.1 -ufitness_app -p --default-character-set=utf8mb4 fitness_db < /tmp/fitness_db.sql
```
导入后 `SHOW TABLES` 应为 13 张；旧机上的演示账号（如 `demo_ai`）随数据一起迁移。

**失败处理**：`Access denied` → 检查账号/主机授权；`Public Key Retrieval is not allowed` → `DB_URL` 保留 `allowPublicKeyRetrieval=true`；中文乱码 → SQL 客户端加 `--default-character-set=utf8mb4`，库排序规则用 `utf8mb4_unicode_ci`。

---

## 4. 配置环境变量

后端所有可变项都是 `${环境变量:默认值}`（见 `backend/src/main/resources/application.yml`），**不需要改 jar 内配置**。

| 变量 | 必需 | 说明 / 示例 |
| --- | --- | --- |
| `JWT_SECRET` | **是（生产）** | ≥32 字节随机串。生成：`openssl rand -hex 32`（Linux）或 PowerShell `-join ((48..57)+(97..102) \| Get-Random -Count 64 \| % {[char]$_})`；不要用仓库默认占位值 |
| `DB_URL` | 否（默认本机） | `jdbc:mysql://127.0.0.1:3306/fitness_db?useUnicode=true&characterEncoding=utf8&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&rewriteBatchedStatements=true` |
| `DB_USERNAME` / `DB_PASSWORD` | 是（若改了账号/密码） | 3.1 中创建的账号与强密码 |
| `CORS_ALLOWED_ORIGINS` | 否 | 默认已含 `http://localhost,https://localhost,...`；**覆盖时必须保留 `http://localhost`** |
| `SERVER_PORT` | 否 | 默认 `8080`；共享隧道固定 8080，不要改 |
| `SQL_INIT_MODE` | 否 | 默认 `always`；已有数据的库可设 `never` |
| `JWT_EXPIRE_SECONDS` | 否 | 默认 `7200` |
| `AI_ENABLED` | 否 | 默认 `true`；`false` 强制 AI 降级 |
| `AI_MODE` | 否 | 启动默认模式：`local`（默认）或 `api`；运行期可由管理员在 AI 页热切换，无需重启 |
| `OLLAMA_BASE_URL` | 否 | 默认 `http://127.0.0.1:11434` |
| `OLLAMA_MODEL` / `OLLAMA_MODEL_NAME` | 否 | 默认 `qwen3:4b-instruct-2507-q4_K_M` / `Qwen3-4B-Instruct-2507` |
| `AI_API_BASE_URL` | 否 | 默认 `https://dashscope.aliyuncs.com/compatible-mode/v1`（OpenAI 兼容） |
| `AI_API_KEY` | API 模式必填 | 阿里云百炼 API Key，仅服务端环境变量注入，禁止提交仓库/下发前端 |
| `AI_API_MODEL` / `AI_API_MODEL_NAME` | 否 | 默认 `qwen-plus` / `通义千问 Qwen-Plus（阿里云百炼）` |
| `AI_TIMEOUT_SECONDS` / `AI_CONNECT_TIMEOUT_SECONDS` | 否 | 本地模式默认 `60` / `3` |
| `AI_API_TIMEOUT_SECONDS` / `AI_API_CONNECT_TIMEOUT_SECONDS` | 否 | API 模式默认 `30` / `5` |
| `LOG_LEVEL` | 否 | 默认 `INFO`，排查可 `DEBUG` |

**推荐（Linux）**：写 `/etc/ftdms/ftdms.env`（`chmod 600`，`root:root`），由 systemd `EnvironmentFile=` 加载：

```bash
sudo install -d -m 750 /opt/ftdms /etc/ftdms
sudo cp backend/target/ftdms-backend-1.0.0.jar /opt/ftdms/
sudo tee /etc/ftdms/ftdms.env >/dev/null <<'ENV'
DB_URL=jdbc:mysql://127.0.0.1:3306/fitness_db?useUnicode=true&characterEncoding=utf8&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&rewriteBatchedStatements=true
DB_USERNAME=fitness_app
DB_PASSWORD=<StrongDbPassword>
JWT_SECRET=<64-hex-chars-from-openssl-rand-hex-32>
CORS_ALLOWED_ORIGINS=http://localhost,https://localhost
ENV
sudo chmod 600 /etc/ftdms/ftdms.env
```

**Windows**：用 `set JWT_SECRET=...` / `$env:JWT_SECRET="..."` 仅注入当前进程；不要写入 bat 后提交。项目自带 `启动后端.cmd` 可一键执行「MySQL 检查（若设了 `DB_URL` 则跳过）→ Ollama（可选）→ 后端 → 隧道（有 `cloudflared-token.txt` 时）」；它使用内置演示 `JWT_SECRET`，正式部署请先设环境变量覆盖。

---

## 5. 启动后端

### 5.1 Linux systemd（推荐）

```ini
# /etc/systemd/system/ftdms.service
[Unit]
Description=FTDMS backend
After=network.target mysql.service

[Service]
WorkingDirectory=/opt/ftdms
EnvironmentFile=/etc/ftdms/ftdms.env
ExecStart=/usr/bin/java -jar /opt/ftdms/ftdms-backend-1.0.0.jar
Restart=on-failure
RestartSec=5

[Install]
WantedBy=multi-user.target
```

```bash
sudo systemctl daemon-reload
sudo systemctl enable --now ftdms
sudo systemctl status ftdms --no-pager
journalctl -u ftdms -n 50 --no-pager
```

### 5.2 直接运行（Linux 前台 / 临时）

```bash
set -a; . /etc/ftdms/ftdms.env; set +a
java -jar /opt/ftdms/ftdms-backend-1.0.0.jar
```

### 5.3 Windows

- 推荐：双击 `启动后端.cmd`（或 `cmd /c 启动后端.cmd /nopause`）；日志在独立 `FTDMS Backend` 窗口。
- 或 PowerShell 手工：

```powershell
$env:JWT_SECRET = "<64-hex>"
$env:DB_USERNAME = "fitness_app"; $env:DB_PASSWORD = "<StrongDbPassword>"
cd D:\project\sport
java -jar backend\target\ftdms-backend-1.0.0.jar
```

### 5.4 等待就绪（轮询探针）

```bash
for i in $(seq 1 60); do
  code=$(curl -s -m 2 -o /dev/null -w '%{http_code}' http://127.0.0.1:8080/api/v1/users/me || true)
  [ "$code" = "401" ] && { echo "READY after ${i}s"; break; }
  sleep 1
done
```

期望：约 10–40 秒内出现 `READY`（首次建表会稍慢）。若 60 秒仍非 401 → 查看后端日志（多半是数据库连接/JWT 配置问题）。

### 5.5 接口自检

```bash
# 1) 未认证探针：401 + code=1002
curl -s -i http://127.0.0.1:8080/api/v1/users/me | head -5

# 2) 注册 + 登录（用户名不可重复；把 deploy_check 换成随机后缀）
curl -s -X POST http://127.0.0.1:8080/api/v1/auth/register \
  -H 'Content-Type: application/json' \
  -d '{"username":"deploy_check","password":"Deploy2026a","nickname":"部署自检"}'
# 期望：HTTP 200，{"code":0,"message":"OK",...}
curl -s -X POST http://127.0.0.1:8080/api/v1/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"deploy_check","password":"Deploy2026a"}'
# 期望：code=0 且 data.token 非空
```

**失败处理**：端口冲突 → 第 1 节；数据库连接失败 → 3.1/3.2；`JWT_SECRET` 相关报错 → 第 4 节。

---

## 6. 公网入口（按需；`lan_only` 可跳过）

### 6.1 共享现有隧道（`shared_tunnel`，推荐；**无需登录 Cloudflare 账号**）

1. 把单独发送的 token 写入单行文件（无空格/换行也行），设置权限：

```bash
printf '%s' '<TOKEN>' > /opt/ftdms/cloudflared-token.txt   # 或项目根目录 cloudflared-token.txt
chmod 600 /opt/ftdms/cloudflared-token.txt
```

2. 确认 7844 出网可达（第 1 节）；启动连接器：

```bash
cloudflared tunnel run --token "$(cat /opt/ftdms/cloudflared-token.txt)" --protocol http2 \
  > /var/log/ftdms-tunnel.log 2>&1 &
# 或 Windows: cloudflared.exe tunnel run --token <TOKEN> --protocol http2
#            或双击 启动公网隧道.cmd（读取项目根 cloudflared-token.txt）
```

Linux 建议用 systemd（`ExecStart=/usr/local/bin/cloudflared tunnel run --token <TOKEN> --protocol http2`、`Restart=always`、`RestartSec=5`）。

3. 期望日志出现 **4 条** `Registered tunnel connection`（`connIndex=0..3`）：

```bash
grep -c 'Registered tunnel connection' /var/log/ftdms-tunnel.log   # 期望 >= 4
```

4. 验证公网入口：

```bash
curl -s -i -H 'Accept: application/json' -H 'Origin: http://localhost' \
  https://api.yikang666.top/api/v1/users/me | head -12
# 期望：HTTP/2 401；JSON code=1002；响应头含 access-control-allow-origin: http://localhost
curl -s -i -X OPTIONS https://api.yikang666.top/api/v1/auth/register \
  -H 'Origin: http://localhost' -H 'Access-Control-Request-Method: POST' \
  -H 'Access-Control-Request-Headers: content-type,authorization' | head -8
# 期望：200 且 Allow-Origin: http://localhost
```

**网络约束**：主机必须能出站访问 Cloudflare 隧道边缘 `region1/2.v2.argotunnel.com:7844`（TCP）与 443；**校园网/部分内网封 7844**（即使 `api.cloudflare.com:443` 可达）。被阻断 → 换网络（手机 USB 共享/热点）或部署到可出网的云主机。  
**错误码对照**：Cloudflare `1033/530` = 连接器不在线（未连上/7844 不通/正在重连）；`502/504` = 边缘连不上源（后端 8080 未启动或链路严重丢包）；带 `Access-Control-Allow-Origin` 的 401 JSON = 正常。  
**多网卡提醒**：避免断开的网卡残留低 metric 默认路由（曾导致连接器反复掉线）；只保留一个可用出口。

### 6.2 自己的 Cloudflare 账号 / 自有域名 / 局域网 / 公网云服务器

不在本手册展开命令，按场景处理：

- **自有 Cloudflare 账号 + 域名**：新建 Named Tunnel，Public Hostname 指到 `HTTP://localhost:8080`，`api` 记录保持橙色云 Proxied；APK 在登录页「高级设置」填 `https://api.<你的域名>/api/v1`（保存在本机，无需重打包）；或改 `frontend/.env.android` 的 `VITE_API_BASE_URL` 重新打包。
- **纯局域网**：不启隧道；App 高级设置改 `http://<主机IP>:8080/api/v1`（同一 Wi-Fi）；Android debug 包需把该 IP 加入 `frontend/android/app/src/debug/res/xml/debug_network_security_config.xml` 并重打包，release 包禁止明文 HTTP。
- **公有云 + Nginx + 证书**：开放 80/443，反代 `127.0.0.1:8080`，配 HTTPS（如 Let's Encrypt）；`CORS_ALLOWED_ORIGINS` 保留 `http://localhost`；其他人用 App 改地址连接。

详见部署报告 6.8/6.9。

---

## 7. AI 报告（本地 Ollama 与阿里云 API 双模式，运行期可热切换）

两种模式均可用；都不可用时 AI 接口仍返回 `code=0` 但 `status=DEGRADED`（仅统计值），其他功能不受影响。

- 启动默认模式由 `AI_MODE=local|api` 决定；API 模式需同时配置 `AI_API_KEY`（阿里云百炼）。管理员可在 App「AI 分析」页「模型服务 · 热切换」卡片点击「本地模型（Ollama）」/「阿里云 API」按钮切换，立即生效、无需重启后端；切换后只影响后续生成的报告，历史报告保留原模型名称与版本。
- 设置接口：`GET /api/v1/ai/settings`（所有登录用户可读，不返回密钥）；`PUT /api/v1/ai/settings {"mode":"local|api"}`（仅 `ADMIN`，响应 `mode/apiConfigured/localModel/apiModel/switchedAt/switchedBy`）。未配置 `AI_API_KEY` 时拒绝切到 API（`code=1001`）。
- API 模式通过 OpenAI Chat Completions 兼容接口调用 `https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions`，默认模型 `qwen-plus`；仅发送 ≤8 KB 统计摘要与允许的建议 ID 枚举，不发送姓名、手机号、用户名；失败/超时按 `DEGRADED` 降级。
- 本地模式仍走 Ollama `/api/chat`，要求如下。

```bash
# 1) 安装 Ollama 后拉模型（约 2.5 GB）
ollama pull qwen3:4b-instruct-2507-q4_K_M
# 2) 用服务方式启动（不要用桌面版 ollama app.exe：实测会占用 11434 但模型列表为空 → 全部 DEGRADED）
#    Windows: 设 OLLAMA_MODELS 后运行 ollama.exe serve（CUDA 时加 OLLAMA_LLM_LIBRARY=cuda_v12、OLLAMA_VULKAN=0）
#    Linux:
OLLAMA_MODELS=<模型目录> ollama serve
# 3) 校验模型已加载
curl -s http://127.0.0.1:11434/api/tags | grep -o 'qwen3:4b-instruct-2507-q4_K_M' | head -1
```

- 模型在另一台机器：后端设 `OLLAMA_BASE_URL=http://<模型机内网IP>:11434`（11434 只应内网可达）。
- 模型推理超时/不可用：自动 `DEGRADED`；可调 `AI_TIMEOUT_SECONDS`；纯 CPU 可能需调大。
- 启动脚本自动读取密钥（可选）：如在 `backend/data/local-env.cmd` 中设置 `AI_MODE`、`AI_API_KEY` 等环境变量，`启动后端.cmd` 会继承并加载；该目录已在 `.gitignore` 中，勿提交密钥。
- 业务规则：区间只能 7 或 30 天；有效记录（饮食∪训练∪体重按日去重）< 3 天返回 `code=5003`（正常提示，非故障）；新账号需先 `POST /api/v1/ai/consent {"scope":"BODY_DIET_TRAINING_30D"}` 再生成。
- 想验证真实模型：先准备 ≥3 天数据，再调用 `POST /api/v1/ai/reports {"periodDays":7}`，期望 `data.status=SUCCESS` 且 `data.content` 为五段式正文。

---

## 8. 验收清单（Definition of Done）

逐项执行并记录结果；全部为 `PASS` 才算部署完成：

| # | 检查 | 命令 / 判据 |
| --- | --- | --- |
| 1 | 后端进程存活 | `systemctl is-active ftdms`（Linux）/ 进程列表有 `java -jar …ftdms-backend-1.0.0.jar` |
| 2 | 端口监听 | `8080` LISTENING（`ss -lntp` / `netstat -ano`） |
| 3 | 数据库已初始化 | 表数量 `13`；`food=12`；`exercise=18` |
| 4 | 就绪探针 | `GET /api/v1/users/me` → HTTP 401、`code=1002` |
| 5 | 注册/登录可用 | register → `code=0`；login → `code=0` 且返回 token |
| 6 | CORS 允许 WebView | 带 `Origin: http://localhost` 的请求/预检响应含 `Access-Control-Allow-Origin: http://localhost` |
| 7 | （共享隧道）连接器在线 | 日志含 `Registered tunnel connection` ≥ 4 条 |
| 8 | （共享隧道）公网可达 | `https://api.yikang666.top/api/v1/users/me` → 401 + CORS 头；手机浏览器同样返回 JSON |
| 9 | AI（可选，本地模式） | Ollama `/api/tags` 含模型；有 ≥3 天数据时生成报告 `SUCCESS`；无 Ollama 时 `DEGRADED` 且 `code=0` |
| 10 | 安全 | `JWT_SECRET` 非默认值；DB 非默认强密码；3306/8080/11434 未暴露公网；token 仅存在于 600 权限文件 |
| 11 | AI 设置与热切换 | `GET /api/v1/ai/settings` 登录可读、响应不含密钥；普通用户 `PUT` → 403/1003；配置 `AI_API_KEY` 后管理员 `PUT {"mode":"api"}` 成功，下一次 G4 报告按 API 模式记录模型信息；未配置密钥时切 API → 1001 |

---

## 9. 失败速查

| 现象 | 原因 / 处理 |
| --- | --- |
| 启动报 `Communications link failure` / `Access denied` | MySQL 未启动、库/账号未建、密码错。按 3.1 建库授权；`DB_URL` 保留 `allowPublicKeyRetrieval=true` |
| 启动报 JWT 相关错误 | `JWT_SECRET` 为空或不足 32 字节；按第 4 节设置 |
| 8080 被占用 | 停旧进程；共享隧道不能换端口 |
| 手机仍显示旧地址/连不上 | 登录页「高级设置」恢复默认或用对地址；当前存储键 `ftdms.remote.v2.baseUrl`（旧 v1 自动清理） |
| Cloudflare 1033 / 530 | 连接器未运行、token 错、或 7844 被网络封（第 6.1 节）；查看连接器日志 |
| 502 / 504 / 间歇超时 | 后端 8080 未起，或主机出口丢包严重（手机热点常见）；看 tunnel 日志是否反复 `Connection terminated` |
| 报“无法连接后端服务”但浏览器能开公网 URL | CORS 缺 `http://localhost`，或 App 地址不对；查 5.5/6.1 |
| AI `DEGRADED` | Ollama 未起/模型未拉/桌面版 `ollama app.exe` 占用但无模型/超时；改用 `ollama serve` 并设 `OLLAMA_MODELS` |
| AI `code=5003` | 有效记录 < 3 天（业务规则）；补数据或换演示数据 |
| 旧 Android WebView `Object.hasOwn is not a function` | 升级 Android System WebView；当前前端已兼容 |
| 旧机数据全丢/想换库 | 用 `mysqldump` 备份/恢复（3.4）；演示账号（`demo_ai` 等）只在旧库中，不在仓库种子 |

---

## 10. 汇报格式（Agent 完成后按此回复委托人）

```text
部署完成：<PASS/FAIL>
主机/OS：<hostname> <os> | JDK <version>
后端：http://<host>:8080/api/v1/users/me → HTTP 401（code=1002）
数据库：<local mysql | docker mysql:8.4 | remote DB_URL>  fitness_db  表=13  种子 food=12 exercise=18
CORS：Origin http://localhost → Access-Control-Allow-Origin: http://localhost
共享隧道：<已连接 4 conns | 未启用(无 token) | 失败：原因>
公网：https://api.yikang666.top/api/v1/users/me → <401 JSON + CORS | 不可用：错误码>
AI：<SUCCESS（模型已加载） | DEGRADED（无 Ollama） | 跳过>
密钥：JWT_SECRET=<已设置/随机>（不回显）；DB_PASSWORD=<已设置>（不回显）；token=<已写入文件，未回显>
待办/风险：<如有>
```

**不要把 token、密码、`JWT_SECRET` 原值写进汇报。** 需要排障时只提供错误码、HTTP 状态与脱敏后的日志片段。
