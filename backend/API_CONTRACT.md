# 前后端联调契约（按实际 Controller / DTO 核对）

统一前缀 `/api/v1`。本文件描述当前实现：8 个接口族、45 个接口（A–H，G 族为 G1–G9；2026-12-30 新增 G8/G9 模型服务设置与热切换）。

## 通用约定

- 请求/响应 JSON。私有接口带 `Authorization: Bearer <token>`，不传 `userId`。
- 所有接口响应封套 `{code,message,data,timestamp,traceId}`。成功 `code=0`；无数据为 `data:null`。
- **业务错误通常仍为 HTTP 200，必须检查 code**。Security 返回 HTTP 401/code1002、HTTP403/code1003。
- 字段校验失败（code=1001）时 `data.errors` 为 `[{field,message}]`；其余业务错误 `data:null`。
- 1001 参数，1002 未认证/令牌失效，1003 无权限，1004 资源不存在或不属于本人，1005 状态冲突，1006 重复，2001 账号/口令错误，2002 账户停用，4001 摄入克重超出 1–2000 g，5001 未授权 AI 分析，5002 模型不可用（保留码，仅日志），5003 有效记录不足，9000 内部错误。
- DTO 可选字段通常省略 null；`data`、统计空均值、空完成率和空目标明确输出 null。调用方不要把缺失或 null 当零值。
- 日期 `yyyy-MM-dd`；日期时间 **`yyyy-MM-dd HH:mm:ss`（空格，不是 T）**；业务时区 `Asia/Shanghai`。
- 所有 `from/to` 查询含首尾，要求 `from<=to`，最多 **366 个自然日**。没有服务端默认范围，除注明外必须同时提供。
- 计划/饮食/体重/目标写日期为 `[今天-365,今天+7]`。训练也受365天补录下界限制，实际时间不得超过当前时间5分钟。
- 动作库/食物库分页 `{list,page,size,total}`，页码从 1 开始，默认 page=1,size=20；page下限1，size收敛为1–100。其余数组查询不是此分页结构。
- 数值字段以 JSON number 传递，金额/营养类最多2位小数。实体id使用后端返回值，不沿用演示数据id。

## A 账户与资料

| 方法/路径 | 请求 | data |
| --- | --- | --- |
| POST `/auth/register` | `{username,password,nickname?,gender?,birthDate?,heightCm?}` | `{id,username,nickname,role,createdAt}`，**不返回token** |
| POST `/auth/login` | `{username,password}` | `{token,tokenType:"Bearer",expiresIn,user:{id,username,nickname,role}}` |
| POST `/auth/logout` | 无 | null，当前令牌失效 |
| GET `/users/me` | 无 | `{id,username,nickname?,gender,birthDate?,heightCm?,role,status,createdAt}` |
| PUT `/users/me` | `{nickname?,gender?,birthDate?,heightCm?}` | `{id,nickname?,gender,birthDate?,heightCm?}`，保存后应GET重查 |
| PUT `/users/me/password` | `{oldPassword,newPassword}` | null |

- username：4–20位字母/数字/下划线；password：8–32位可见ASCII且同时含字母和数字。
- nickname：1–50字，首尾不可空白；gender：MALE/FEMALE/UNKNOWN；birthDate不可晚于今天；heightCm：100–250。
- 资料字段缺省/null表示不修改；昵称与出生日期空字符串表达清除。身高目前没有清除接口。
- 注册后需另调用登录。新账户没有训练、饮食、体重或服务端默认目标。

## B 目标

`Goal = {id,effectiveDate,kcal,proteinG,carbG,fatG}`。

| 方法/路径 | 请求 | data |
| --- | --- | --- |
| GET `/goals/current?date=...` | date可省略，默认今天 | Goal 或 null，取不晚于date最近一条 |
| POST `/goals` | `{effectiveDate,kcal,proteinG?,carbG?,fatG?}` | Goal，同日覆盖 |
| GET `/goals/history?from=...&to=...` | 生效日期范围 | Goal[]，生效日期升序 |

kcal：500–6000；三营养素：0–1000，省略时保存0。

## C 动作、计划与实际训练

| 方法/路径 | 请求 | data |
| --- | --- | --- |
| GET `/exercises` | keyword?,muscleGroup?,page?,size? | 分页，list项`{id,name,muscleGroup?,equipment?,isPublic}` |
| GET `/plans` | from,to,status? | `[{id,plannedDate,title?,status,itemCount}]`，日期/id倒序 |
| GET `/plans/{id}` | 无 | `{id,plannedDate,title?,status,note?,items:[{exerciseId,exerciseName,targetSets,targetReps,targetWeightKg?,orderNo}]}` |
| POST `/plans` | PlanSave | `{id,plannedDate,title?,status}` |
| PUT `/plans/{id}` | PlanSave | `{id,status,updatedAt}` |
| POST `/plans/{id}/status` | `{status:"COMPLETED"或"CANCELLED"}` | `{id,status,updatedAt}` |
| GET `/workouts` | from,to（logDate范围） | `[{id,planId?,performedAt,logDate,note?,sets:[{exerciseId,exerciseName,setNo,weightKg?,reps}]}]` |
| POST `/workouts` | WorkoutCreate | `{id,logDate,planId?}` |
| DELETE `/workouts/{id}` | 无 | null |

`PlanSave = {plannedDate,title?,note?,items:[{exerciseId,targetSets,targetReps,targetWeightKg?,orderNo?}]}`。

- items完整替换，长度1–20；targetSets1–20，targetReps1–100，targetWeightKg0–500，orderNo0–99。
- 计划只能从 PLANNED 单向进入 COMPLETED/CANCELLED，不能回退或重复变更；终态不能编辑。
- 无物理删除计划接口，应取消。

`WorkoutCreate = {planId?,performedAt,note?,sets:[{exerciseId,setNo?,weightKg?,reps}]}`。

- sets长度1–50；setNo1–20，weightKg0–500（null可表示自重），reps1–100。
- **计划完成与实际记录独立**：保存workout不会完成plan，完成plan不会创建workout。仅打卡不应伪造实际组。
- “记录并完成”需要先 POST workout，成功后 POST plan status；第二步失败不能自动重发workout而制造重复记录，应提供单独完成状态的重试。
- 当前允许多条workout关联同一plan，校验plan归属，不要求同日或动作匹配；可为已完成计划补录实际训练。
- 不传planId即临时训练，单独计数。删除workout不会回退plan完成状态。
- 建议显式传每个动作的setNo，避免依赖默认编号。无修改workout接口；界面不要显示不存在的更新操作。

## D 食物与饮食

| 方法/路径 | 请求 | data |
| --- | --- | --- |
| GET `/foods` | keyword?,state?,page?,size? | 分页，list项`{id,name,kcalPer100g,state,isPublic}` |
| GET `/foods/{id}` | 无 | `{id,name,brand?,kcalPer100g,proteinPer100g,carbPer100g,fatPer100g,state,source}` |
| GET `/diets` | date必填 | `[{id,meal,foodId,foodName,grams,snapshotKcal,snapshotProteinG,snapshotCarbG,snapshotFatG}]` |
| POST `/diets` | `{recordDate,meal,foodId,grams}` | `{id,recordDate,meal,grams,snapshotKcal,snapshotProteinG,snapshotCarbG,snapshotFatG}` |
| PUT `/diets/{id}` | `{meal?,grams?}` | 同新增响应 |
| DELETE `/diets/{id}` | 无 | null |
| GET `/diets/summary` | date必填 | `{date,kcal,proteinG,carbG,fatG,target:Goal或null,meals:{BREAKFAST:[],LUNCH:[],DINNER:[],SNACK:[]}}` |

- state：RAW/COOKED/BRAND；meal：BREAKFAST/LUNCH/DINNER/SNACK；grams1–2000。
- 列表不含三营养素，选择食物后取detail。新增只传foodId/grams，**权威换算由后端完成**。
- snapshot为实际摄入营养量，不是每100g。修改克重按原快照与原克重比例换算（2位小数），保留原来源；不读取最新食物库。仅修改餐次不改快照。换食物需删除旧记录并新增。
- 无记录时summary合计为0、meals全空；趋势统计用recorded标志区分无记录和0摄入。

## E 身体数据

| 方法/路径 | 请求 | data |
| --- | --- | --- |
| PUT `/body-records` | `{recordDate,weightKg,note?}` | `{id,recordDate,weightKg}`，同用户同日upsert |
| GET `/body-records` | from,to | `{list:[{id,recordDate,weightKg}],validDays,total}`，日期升序、非分页 |
| DELETE `/body-records/{id}` | 无 | null |

weightKg20–300。列表仅有效日，不补零；note不在当前读DTO中。

## F 服务端统计

所有路径均 GET，必须from/to。前端优先展示服务端统计，不以本地全量重算代替。

| 路径 | data及口径 |
| --- | --- |
| `/stats/workouts` | `{plannedCount,completedCount,cancelledCount,completionRate,extraWorkoutCount}`。plannedCount含已取消；完成率=completed/(planned-cancelled)，0–1，分母0返回null |
| `/stats/intake` | `{days:[{date,kcal,recorded}],avg:{kcal,proteinG,carbG,fatG}或null,validDays,target:Goal或null}`。包含区间每一天；无记录kcal=null，recorded=false；avg是**整个所选区间有效日**平均，不必然七日 |
| `/stats/weight` | `{points:[{date,weightKg}],first,last,change,sevenDayAvg,validDays}`。points仅有效日；change=last-first；七日窗口以to为锚、并限于所选区间，validDays为该窗口有效日数；无值返回null |

## G AI 健身分析

`scope` 首版唯一取值 `BODY_DIET_TRAINING_30D`。授权与报告均按令牌身份隔离，管理员不可读取。

| 方法/路径 | 请求 | data |
| --- | --- | --- |
| GET `/ai/consent` | 无 | `{granted,scope,grantedAt?,revokedAt?}`；从未授权 `granted=false`，scope 返回默认范围 |
| POST `/ai/consent` | `{scope}` | `{granted:true,scope,grantedAt}`；已有有效授权时幂等返回原记录 |
| DELETE `/ai/consent` | 无 | `{granted:false,revokedAt}`；无有效授权返回5001 |
| POST `/ai/reports` | `{periodDays?}` | 报告视图，见下；未授权5001，有效记录<3天5003 |
| GET `/ai/reports` | page?,size? | 分页 `{list,page,size,total}`，项为 `{id,periodStart,periodEnd,periodDays,status,validDays,createdAt}`，生成时间/id倒序 |
| GET `/ai/reports/{id}` | 无 | 报告视图 + `summaryJson`（DS15），仅本人 |
| DELETE `/ai/reports/{id}` | 无 | null，物理删除，仅本人 |

`periodDays` 可省略，缺省30，只接受7或30。报告视图：
`{id,periodStart,periodEnd,periodDays,status,content,modelName,modelVersion,validDays,createdAt,notice}`。

- `status`：`SUCCESS` 或 `DEGRADED`。`SUCCESS` 表示本地模型选择了本次允许的预设建议，且服务端从 DS15 渲染了正文；不可达、超时、空响应或非允许建议 JSON 均返回 HTTP200 + code0、`status=DEGRADED`、`content=""`，详情保留 `summaryJson`；不返回5002。
- 模型只接收后端统计摘要和本次允许的候选建议，不接收姓名、手机号、用户名等身份标识；模型只选择一个建议 ID，其自由文字、数字、日期或多余字段不会进入正文。
- 有效天数 = 饮食记录日 ∪ 实际训练记录日 ∪ 体重记录日；缺失日不补零、不参与均值。饮食仅为已记录的摄入，不代表全天实际摄入。训练完成率分母排除取消计划，无可用分母时不显示为 0%。
- 正文五段：【数据概况】【训练执行】【营养摄入】【体重趋势】【可采取的调整】。区间、覆盖天数、训练、营养和体重事实直接从摘要确定性渲染；最后一段由服务端输出已审核的建议模板，不用模型正文。旧版未验证正文不再向用户展示，历史列表/详情仍可查看统计并删除旧报告。
- `summaryJson` 为生成时快照，序列化≤8KB；`validDays` 与报告列表同源；公开接口路径及字段不变。
- 服务端配置：本地模式 `OLLAMA_BASE_URL`（默认 `http://127.0.0.1:11434`）、`OLLAMA_MODEL`、`AI_TIMEOUT_SECONDS`（默认 60 秒）、`AI_ENABLED`；API 模式 `AI_API_BASE_URL`（默认阿里云百炼 OpenAI 兼容入口）、`AI_API_KEY`、`AI_API_MODEL`（默认 `qwen-plus`）、`AI_API_TIMEOUT_SECONDS`。生成接口等待模型时不占用数据库连接；模型进程未启动时连接快速失败并降级。
- 两种模式可通过设置接口运行期热切换（无需重启）：

| 方法/路径 | 权限 | 请求 | data |
| --- | --- | --- | --- |
| GET `/ai/settings` | 已登录 | 无 | `{mode,apiConfigured,localModel,localModelName,apiModel,apiModelName,switchedAt?,switchedBy?}`；绝不返回 API 密钥 |
| PUT `/ai/settings` | 仅 ADMIN（否则 HTTP 403/code 1003） | `{mode:"local"或"api"}` | 切换后的设置视图；`mode=api` 但未配置 `AI_API_KEY` 返回 1001 |

- `mode` 为当前生效模式（`LOCAL`/`API`），热切换立即作用于后续 G4 生成；`switchedAt/switchedBy` 记录最近一次热切换，重启后回到 `AI_MODE` 配置的默认模式。报告 `modelName/modelVersion` 随模式记录（本地为 Qwen3-4B；API 为阿里云百炼与上游返回模型标识）。

## H 管理（仅 ADMIN）
- POST `/admin/exercises`：`{name,muscleGroup?,equipment?}`。
- PUT `/admin/exercises/{id}`：`{name?,muscleGroup?,equipment?,status?}`。
- POST `/admin/foods`：`{name,brand?,kcalPer100g?,proteinPer100g?,carbPer100g?,fatPer100g?,state,source}`。
- PUT `/admin/foods/{id}`：`{kcalPer100g?,proteinPer100g?,carbPer100g?,fatPer100g?,source?,status?}`；无重命名/改state字段。
- 上述返回`{id,name,status}`。食物每100g能量0–900，三营养素0–100。
- PUT `/admin/users/{id}/status`：`{status:"ACTIVE"或"DISABLED"}`；管理员不能停用自己。
- 前端路由判断不是权限边界；普通用户调用应由后端拒绝。每次JWT请求都会核对账户当前状态与角色，停用/删除账户的旧令牌返回401/code1002。

## 验证范围

`ApiIntegrationTest` 使用真实过滤器、控制器、服务与H2事务验证；不等价于MySQL验收、移动网络与Android真机验收。不要将浏览器本地模拟数据测试当作服务端隔离证明。
