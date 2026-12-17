# 2026-12-16 实施记录：W0–W5（"直接全部做完"）

> 基线：`main @ fd1e611`（0.0.10）→ 工作分支 `feat/airko-v2-all`：W0–W5 实现 `d465548` → 真机反馈迭代 `32de779`、`029dafd` → 第二批 9 项 `2f51931`。**0.0.11 于 2026-12-17 发布**（main + tag `airko-0.0.11`）。
> 相关设计稿：`takeover/designs/2026-12-16-w0-scope-reset.md`、`takeover/designs/2026-12-16-w1-trust-fixes.md`。
> **注意**：W0–W5 实现当时未连接 Android 设备，以下第 0–5 章主要基于编译与 JVM 单测（逐项标注已验证/未验证）；后续两轮反馈（见「真机反馈迭代」与「第二批 9 项反馈」两章）已在 OPPO Pad 4 Pro（Android 17 / ColorOS 17）上逐项真机验证。

## 0. 总览：24 条 + W0/W1 的落地位置

| 条目 | 状态 | 落地内容 / 入口 |
|---|---|---|
| W0: 5 只留 Ubuntu/Debian + code-server | ✅ 代码+单测 | `RootfsDistroCatalog` 6→2；`WorkspaceDesktopCatalog` 10→2；删除 custom；DB `34→35`（删 custom 列、旧值→none）；旧 rootfs/文件保留；`Migration_34_35_Test` 仅编译（androidTest）。 |
| W0: 6 删快捷消息 + SSH/远程主机 | ✅ 代码+单测 | Quick Messages 与 SSH 全链路删除；`PreferenceStoreV5Migration` 清旧 key；`LegacySshCleanup` 清旧 prefs/Keystore alias；7 语言 strings 清理；web-ui 残留删除（未重建，见 §5）。 |
| W1 A1.1 审批语义 | ✅ 单测 | `DeviceControlStatusSheet` checked=!autoApprove（不翻转存储值）；`LocalTools`/`ChatToolFactory` 去掉 workspace allowAll → device 的隐式放行；`DeviceApprovalPolicyTest` 2；7 语言文案。 |
| W1 A1.2 system 永不裁 | ✅ 单测 | `ai/ui/Message.kt` `trimContextPreservingSystem`；GenerationLoop 接入；`MessageTokenLimitTest` +8（239 tests in ai）。 |
| W1 A1.3 流式 429/5xx | ✅ 单测 | `ai/util/StreamingFailure.kt`；5 providers onFailure 统一；GenerationLoop 链式判定+Retry-After；`StreamingFailureTest` 12。 |
| W1 A1.4 混合工具批 | ✅ 单测 | `ToolBatchPolicy`；整批等审批、按原序各执行一次；`ToolBatchPolicyTest` 13。 |
| W1 7 Enter 发送 | ✅ 单测+真机待验 | `ChatInputEnterPolicy.kt`；硬件/IME 统一 reducer；Shift+Enter 换行、composing 不误发；`sendOnEnter` 默认 true（新装/未显式存 false 仍 false）；`ChatInputEnterPolicyTest` 13。 |
| W1 8 `/` `@` 选中即发 | ✅ 单测+真机待验 | `onSelected` 改 suspend；`ChatPage` await 副作用后 send；鼠标点选不发送；裸 `/` `@` 不再直接发裸字符；`ChatInputEnterPolicyTest` 13。 |
| W1 12 浅色图标 | ✅ 静态修复/无截图对照 | `SettingPage` "模型与服务"组由 `tertiaryContainer/onTertiaryContainer` 改为 `secondaryContainer/onSecondaryContainer`（Black 等主题的浅色 tertiaryContainer 本身是深色，故看起来像深色模式图标）；未做真机浅色/深色截图对比。 |
| W1 24 止血 + W3 根治 | ✅ 单测+编译；真机待验 | seal（`InterruptedToolSeal.kt`）不再删除带未执行工具的助手消息；取消/中断只封存；`ChatService` 流式期间每 2s 增量落库 + 结束最终落库；无步数上限；`InterruptedToolSealTest` 8 + ChatService 相关测试。**不提供进程被杀后的自动续跑**；见 §4。 |
| 1 虚拟屏 | ⚠️ 代码完成，真机未验 | `virtualscreen/` 新模块：AIDL `IShizukuVirtualDisplayService`、`ShizukuVirtualDisplayService`、`VirtualDisplayController`/`VirtualDisplayManager`、`VirtualDisplayFrames`、`VirtualScreenPage`；Shizuku UserService 以 shell 身份 `DisplayManager.createVirtualDisplay`（Zafiro MIT 适配）；预览 `ImageReader`；直接触摸注入；`virtual_screen_*` 工具 10 个。 |
| 2 虚拟屏按平板参数 | ⚠️ 默认值实现 | `defaultMetrics`：`WindowManager.maximumWindowMetrics` 宽高 + `configuration.densityDpi`（即当前设备/平板全屏参数）；未做外接显示器参数选择。 |
| 9 后台/首页/通知/灵动岛/强制打断 | ⚠️ 代码完成，真机未验 | `AgentControlService`：常驻通知（虚拟屏、强制打断、打开 Air-Ko）+ `TYPE_APPLICATION_OVERLAY` 顶部胶囊（点击展开控制面板：虚拟屏/打开 App/强制打断）；`AgentControlHub` 跨进程状态；首页 `AgentHomePanel` 常驻入口与运行条；`AgentTopBarStatus`。授权入口在 设置 → Agent 实验室。 |
| 10 鼠标形象 | ⚠️ 代码完成，真机未验 | `AgentPointer`；`PointerOverlayView` 主屏鼠标（不可触摸 overlay）；虚拟屏预览 `PointerGlyph`；`device_tap/swipe/long_press` 与 `virtual_screen_tap/swipe/long_press` 更新指针；另有 "设置 → Agent 实验室" 说明。 |
| 20 敏感权限提醒 | ✅ 逻辑+编译 | `AgentControlHub.sensitiveCapabilities`（虚拟屏/摄像头/麦克风/屏幕控制）；通知标题 "Air-Ko 正在使用敏感能力：…"；悬浮胶囊和面板同样显示；`AgentControlService` 跟随状态自动出现/收起。 |
| 21/22 熄屏/后台运行设置 | ✅ 逻辑+编译；真机待验 | `AgentPowerSetting`（空闲自动熄屏、运行时保持常亮、允许熄屏后继续、唤醒锁）；设置页 设置→Agent 实验室；`AgentPowerEffect` 用 `keepScreenOn`；`AgentControlService` 在允许时持有 partial wake lock；关闭"允许后台继续"时 `ACTION_SCREEN_OFF` 触发强制停止。 |
| 3 取消步骤/工具数/深度限制 | ✅ 代码+编译 | GenerationLoop 步数循环改为无上限（`maxSteps` 参数保留但不生效）；`HarnessSettingPage` 显示"无上限"；子智能体深度/并发成为可调阀门（默认 1 / 8，可设 0 禁止），不是硬编码限制。 |
| 4 DSH 式 Ubuntu/底层连接 | 🟡 部分落地 | W0 目录/桌面收敛；**code-server 每工作区独立回环端口 18081–18180**（`codeServerPortForWorkspace`，start/stop/probe 用各自端口，不再 `pkill` 其它工作区）；保留已有终端热池；未重写 proot/rootfs 连接层。`--auth none` 仅回环仍未改。 |
| 17 DSH 式计费/用量 | ✅ 代码+单测 | `usage/UsageLedger`（JSONL 追加账本，DSH 字段 input/output/cacheRead/cacheWrite/reasoning/total，缺失=null 不造 0）；`UsageLedgerPage`；主循环每一步与每个成功重试、标题/建议/压缩/记忆/主动/子智能体都记录；不混入价格估算，余额仍以 Provider 账户为准。 |
| 23 子智能体 | ⚠️ 逻辑+单测；真机待验 | `subagent/SubagentTools` + `SubagentRegistry`；`subagent_spawn/result/cancel/list`；GenerationLoop 按当前 model/assistant/tools 递归重建子智能体；子智能体不能绕过审批（需审批调用直接 Denied 返回）；默认 depth=1/active=8；顶栏 `AgentTopBarStatus` + 首页条显示运行/后台计数。 |
| 11 Prompt 整体优化 | 🟡 重点重写，不是逐字重写所有 prompt | 新增 `AgentPolicyPrompt`（长任务、工具纪律、审批、虚拟屏、子智能体、上下文、验证交付）注入所有聊天；新增虚拟屏/子智能体/字体/主动助手的专用说明与工具描述；原有助手系统 prompt 与用户自定义优先级保留，未逐字重写全部历史 prompt。 |
| 13 主动提问/提醒 | ✅ 代码+单测；真机待验 | `proactive/`：`ProactiveNotificationListener`（通知使用权）+ 可选屏幕文字摘要（无障碍已连接时只读）+ `ProactiveService` 定时循环 + `ProactiveEngine` fast model 判定 JSON + 冷却/每小时上限/静默时段 + 通知 + 可选追加到最近对话 + 用量记 `proactive`；默认关闭；权限入口在 Agent 实验室；`ProactiveSettingsCheckTest`。 |
| 18 实时语音通话 | ⚠️ 实验实现，真机未验 | `RealtimeCallActivity`：连续流式 ASR → 现有聊天模型 → TTS → 自动重听；可静音/挂断；会话期间显示麦克风敏感状态；同一会话上下文；非 Provider 原生 Realtime/WebRTC。 |
| 19 实时视频通话 | ⚠️ 实验实现，真机未验 | 同上 + 本地摄像头预览（Camera API，可切换/关闭）；每次用户语音发送时把最新 JPEG 画面随消息给模型；摄像头敏感状态。 |
| 14 向量记忆 | ✅ 实验开关+单测 | `VectorMemoryIndex`：纯本地 signed feature-hashing（CJK 单字+bigram，Latin words）+ 余弦相似度，附加到 `## 向量记忆检索（实验）`，不改完整记忆注入；Agent 实验室开关；`VectorMemoryIndexTest`。非语义 embedding、不持久化向量。 |
| 15 字体库 + 描述 + 自创语言 | ✅ 代码+编译；真机待验 | `FontLanguagePage`（上传 TTF/OTF/TTC → 拷贝到 filesDir/fonts → 校验 → 描述/编辑/删除/启用；自创语言笔记）；`FontTools`（`font_library` / `font_use` / `font_reset`）；`buildFontLanguagePrompt` 注入系统提示；所选字体复用既有 `displaySetting.chatCustomFontPath` 渲染聊天正文。 |
| 16 DSH 插件兼容 | 🟡 T0 已实现，T2/T3 未实现 | `DshCompat`：导入 DSH 风格 `SKILL.md`（frontmatter+正文）或 `prompt/instructions/systemPrompt` JSON 为 Air-Ko 提示词插件并启用；`DshCompatPage` 说明 T0/T1/T2/T3 分层；不执行 Cordis Host JS，不加载 Client UI 插件。`DshCompatTest` 7。 |

## 1. 新增设置与入口（用户怎么找）

- **设置 → Agent 实验室**（`SettingPage` 新增入口）：虚拟屏入口/停止、悬浮窗授权、通知控制；主动助手全部开关；熄屏/后台/唤醒锁；子智能体深度与并发；向量记忆；用量账本/字体语言/DSH 兼容入口。
- **对话页顶部**：运行/等待时通知+悬浮胶囊（需悬浮窗权限），右侧显示"子智能体 n · 后台 m"。
- **输入框上方**：常驻"虚拟屏 / 语音通话 / 视频通话 / 实验室"四个入口；虚拟屏运行中显示当前 App 与查看/停止。
- **通知**：Agent 控制通知（打开 Air-Ko / 虚拟屏 / 强制打断）；敏感权限在标题显示；主动提醒通知（"Air-Ko 想和你聊聊"）。
- **权限**：悬浮窗 `SYSTEM_ALERT_WINDOW`（Agent 实验室按钮跳系统授权）；通知使用权（系统"通知使用权"页）；POST_NOTIFICATIONS；麦克风/摄像头（通话 Activity 内请求）；Shizuku 授权（虚拟屏）。均不静默索取。
- **迁移**：旧设置/旧备份兼容由 W0 单测覆盖；`Migration_34_35_Test` 是 androidTest，需要真机/模拟器跑。

## 2. 验证记录

运行环境：Windows 11，JDK 17（`C:\Program Files\Eclipse Adoptium\jdk-17.0.20.101-hotspot`），Gradle 9.6；无 Android 设备（`adb devices` 为空）。

已运行（最终状态以交付时复跑为准）：
- `:app:compileDebugKotlin -x :web:buildWebUi` — BUILD SUCCESSFUL。
- `:app:testDebugUnitTest -x :web:buildWebUi` — 75 个测试类 / **600 tests / 0 failed / 10 skipped**（含 `RealtimeCallLogicTest` 25、`SubagentRegistryTest` 4、`UsageLedgerTest` 4、`DshCompatTest` 7、`VectorMemoryIndexTest` 5、`ProactiveSettingsCheckTest` 4 等）。
- `:ai:testDebugUnitTest` — 239 tests / 0 failed（含新增 12+8，与 W1 报告一致）。
- `:workspace:testDebugUnitTest -x :web:buildWebUi` — **48 tests / 0 failed / 13 skipped**（含新增"每工作区独立端口"测试；13 个 Windows 上 skip 的用例）。
- `:app:compileDebugAndroidTestKotlin -x :web:buildWebUi` — BUILD SUCCESSFUL（Migration_34_35_Test 仅编译；未运行）。
- `:web:buildWebUi` — 已修复：在 `web-ui` 执行 `CI=true pnpm install --no-frozen-lockfile`（补齐 `cookie` 等缺失模块），然后 `pnpm run build` 成功，重建 `web/src/main/resources/static`。Gradle 的 `:web:buildWebUi` 通过 `cmd` 调 pnpm 时需要 `CI=true`（否则 pnpm 触发安装确认而失败）；在 cmd 中 `set CI=true` 后 `:app:assembleDebug` 完整成功。
- `:app:assembleDebug`（含 web build，`CI=true`）— **BUILD SUCCESSFUL in 2m 10s**；产出 `app/build/outputs/apk/debug/app-universal-debug.apk`（100M）、`app-arm64-v8a-debug.apk`（84M）、`app-x86_64-debug.apk`（85M），时间 2026-12-16 13:53。
- 新 `:app:testDebugUnitTest` 复核：600 tests / 0 failed / 10 skipped；`:ai` 239 / 0 failed；`:workspace` 48 / 0 failed / 13 skipped。

未运行/未验证：
- 任何真机/模拟器手测：虚拟屏创建/启动/触摸/截图、悬浮胶囊与权限、通知、鼠标、Shizuku 绑定、IME/硬件 Enter、摄像头/麦克风实时通话、通知使用权与主动助手、无障碍读屏、Room 34→35 迁移。
- 全模块 `./gradlew test`、`lint`、`assembleRelease`、`connectedAndroidTest`、Baseline Profile 重新生成。
- 真实 Provider 的 429/503 流式失败（仅单测 helper + 决策）；真实付费/用量与 Provider 用量逐项对账；真实 DSH Host 插件。

## 3. 关键实现说明（便于 review）

- **虚拟屏**：适配自 Zafiro（MIT，2026-12 快照）的 Shizuku UserService 方案。App 侧 `ImageReader` 出帧，`VirtualDisplayController` 把 surface 交给特权服务；服务里反射 `DisplayManager`、`createVirtualDisplay`、`ActivityTaskManager.startActivityAsUser`、InputManager 注入触摸。服务端 `destroy()` 保留 Shizuku 固定事务号 `16777114`；客户端以 Binder token 注册死亡清理。**虚拟屏没有无障碍节点树**，AI 依赖 `virtual_screen_screenshot` 图像 + 坐标点击/滑动/长按/按键/ASCII 输入；不支持中文 `input text` 的情况请用主屏或手工输入。部分 App（相机、支付、DRM）拒绝虚拟屏；主屏正在前台的 App 会拒绝被拉到虚拟屏（防抢焦点）；这些失败都返回可读错误。
- **Agent 控制面**：`AgentControlHub` 是纯状态出口；`AgentControlService` 同时负责通知、悬浮胶囊、主屏鼠标指针、可选 partial wake lock。`start()` 只在有活跃任务/敏感能力时调用；全部结束后 2.5 秒自停。强制打断走 `AgentControlHub.requestStop()` → `AirKoApp` 中 `stopAllHandler` → `ChatService.stopGeneration()`（所有活动会话）。通知/悬浮窗不可用时，其余功能仍可用（只是没有胶囊/通知）。
- **无步数上限**：`GenerationLoop` 改 `while(true)`；循环只由无工具可执行、等待审批、用户停止、取消或异常退出。上下文预算、工具输出截断（资源阀门）仍在；子智能体深度/并发有限（可调）；不再有 `effectiveMaxSteps` / 32 步静默结束。MemoryConsolidator 仍传 `maxSteps`，现已不生效。
- **子智能体**：`bindSubagentTools` 在每次 `generateText` 开始时用当前 settings/model/assistant/memories/conversation/workspace 重建四个控制工具；子智能体是**递归 `GenerationLoop.generateText`**，独立消息列表，最后一条 assistant 文本作为结果返回。`subagentDepth` 参数只用于计数/限深；默认 maxDepth=1（根 0 可派 1 层；第 1 层不可再派），maxActive=8（含后台，0=禁止）。子智能体遇到 `needsApproval=true` 的 Auto 工具 → 直接 `Denied` 错误结果；`ask_user` 被过滤。后台子智能体在 `SubagentRegistry` 的进程级 scope 运行，`subagent_result(wait=true)` 可取回；进程死亡后结果不持久。
- **用量账本**：`UsageLedger.record` 在 GenerationLoop 每次成功 stream/non-stream 请求后调用（含 `attempt`）；标题/建议/压缩在 ChatService 直接 provider 调用处记录；记忆整理经 GenerationLoop 记 `memory`；主动助手记 `proactive`；子智能体记 `subagent`；翻译/OCR 等其它直接调用暂未全部覆盖。主循环一步多工具仍是一条请求一行记录（与 DSH 每请求记账一致）；重试只有成功拿到 usage 的 attempt 会落一行，失败且无 usage 的 attempt 只体现在 `attempt` 编号。账本文件 `filesDir/usage_ledger.jsonl`，>8MB 时保留最近 4000 行；UI 聚合按量排序。
- **持久化**：ChatService collect 中每 ≥2s `saveConversation(scheduleNext=false)`；最终 `onCompletion` 再保存；`scheduleNext=false` 防止周期保存触发队列调度副作用；同一 collect 串行调用，避免旧快照覆盖新快照。**没有**跨进程恢复"正在生成的半截消息"的自动续跑，也没有把每个流式 token 落盘；进程被杀最多丢约 2s 增量，之后用户可继续发消息（seal 保证旧未执行工具不会让整条消息被删）。
- **连接/端口**：`codeServerPortForWorkspace(id)` 映射到 18081–18180；`WorkspaceDesktopCatalog.plan` 接收 `codeServerPort`（默认 8081 供旧测试/兼容）；`desktopPlan` 传入派生端口；start/stop 脚本按 `code-server.*--bind-addr 127.0.0.1:<port>` 精确匹配，避免旧版全局 kill；未改 `--auth none` 与 rootfs/proot 传输。
- **Prompt**：`AgentPolicyPrompt` 只追加于 `includePlugins=true` 的聊天生成（记忆整理等内部调用不受影响）；`buildPromptExtras` 每步重建，因此虚拟屏在工具调用打开后下一步即看到提示；字体/语言与向量记忆块也在此；虚拟屏 block 在运行时提示模型优先用 `virtual_screen_*`。

## 4. 已知限制 / 未完成（必须如实告知用户）

1. **无真机验证**是最大风险；虚拟屏、overlay、通知动作、Shizuku 隐藏 API、IME 路径、摄像头/麦克风、无障碍读屏、迁移都需要设备验证。没有设备时只能保证编译/单测/JVM 逻辑。
2. **"实时"通话的边界**：当前为"连续流式 ASR → 聊天模型 → TTS"的通话循环，并非 Provider 原生 Realtime/WebRTC 全双工；用户说话打断 TTS 的 barge-in、真正并行双向音视频、回声消除/降噪依赖系统与现有 ASR/TTS；视频是"每句话附一张最新画面"，不是连续视频流。不能把它宣传成已实现 WebRTC 级实时。
3. **DSH 插件兼容**：只落地 T0（SKILL.md/提示词 JSON 导入为提示词插件）；T1 MCP 可手工配置；T2 Cordis Host 插件需 Node/DSH sidecar，未实现；T3 Client UI 插件不兼容。见页面内说明。
4. **向量记忆**是本地哈希向量实验，不是语义 embedding；`VectorMemoryIndex` 未持久化索引，每次请求重算；未接入真实向量库。
5. **24 根治有限**：seal + 2s 快照 + 无步数上限 + 修复 system 裁剪/混合审批/流式重试；但未实现 DSH 式 durable run / 事件级 resume / 重放；`finish_reason=length` 等截断仍按普通结束；进程死亡后的在途工具/生成不会自动恢复。
6. **Prompt**：整体重写为增量 policy + 新工具说明；历史 prompt（标题/建议/压缩/翻译/OCR 等）未逐条重写；用户自定义系统提示优先级不变。
7. **DSH 计费**：只记 Provider 报告的 usage，不是账单；部分受管/第三方工具内部开销无法看到；翻译/OCR 等尚未全部入账；不提供余额扣减。
8. **code-server**：仍 `--auth none` 绑回环；Web 端口代理若被用户开放到局域网/公网会放大风险（沿用旧设计）；未实现独立认证。W0 设计的"多工作区共享进程/kill"已用端口隔离部分缓解，但 rootfs/proot 连接层未重构。
9. **web-ui**：后端与前端源码都已删快捷消息；已重新 `pnpm install` 并 `pnpm run build`（1m44s），静态资源已更新；`assembleDebug` 含新静态资源构建成功。node_modules 已重装（约 360M；不在 git 版本控制）。
10. **新 UI 文案**：新加页面/按钮主要中文硬编码；按仓库 AGENTS，仅用户明确要求多语言时才做全量本地化。旧功能 7 语言字符串继续维护。
11. **图标 12**：静态修复 + 无截图对照；如果用户看到的是其它页面/主题，仍需截图确认。
12. **Baseline profile** 仍含 QuickMessage 符号（generated 产物，未重生成）；release 前应重新生成。
13. **子智能体**：默认深度 1 意味着子智能体不能再派子智能体；后台结果仅在进程内；子智能体是同一模型/助手与工具，审批受限；没有独立计费限额（仅并发/深度阀门）；可能成本更高。
14. **主动助手的"发现有趣的事"**：当前只读取最近通知、可选屏幕文字摘要，并结合用户填写的兴趣描述判断是否提醒；不会主动联网搜索/订阅全网新话题（要联网检索需接搜索服务并另做去重/频率控制）。开启后需通知使用权/可选无障碍；默认关闭。

## 5. 收尾清单（交付前核对）

- [x] `:app:compileDebugKotlin` 绿（含 web build 的最终 assemble 也通过）。
- [x] `:ai:testDebugUnitTest :app:testDebugUnitTest :workspace:testDebugUnitTest -x :web:buildWebUi` 全绿（239 / 600 / 48；failure 0）。
- [x] `pnpm install` 修复 + `pnpm run build` + `assembleDebug`（含 web，`CI=true`）成功，APK 已产出。
- [x] 更新 README 新功能/限制说明。
- [x] commit 到 `feat/airko-v2-all`（`d465548`，未 push）。
- [x] 最终报告只声称已验证的内容；真机项列为"待真机验证"。

---

# 2026-12-17 真机反馈迭代（用户 4 点反馈）

真机：**OPPO Pad 4 Pro（OPD2409）**，Android 17 / API 37，ColorOS 17.0.0.103(CN01)，Shizuku 13.6.0 已运行并授权；`adb devices` 在线。本轮不再只是静态编译，以下均做了真机安装、操作、截图与 `dumpsys notification` 对照。

## 1. 虚拟屏慢/难操作/画质低

**根因**：旧实现把虚拟屏按 3392×2400@420dpi 原生像素渲染，却把预览/AI 截图都压到 **360px 宽**（低功耗模式）且 80ms 才出一帧；直接触摸用两套 Compose 手势识别，DOWN 要等点击/滑动阈值，拖动起步丢失；底部提示条还遮住预览。冷启动 Shizuku 绑定约 1s 暴露在点击应用之后。

**修改**（`virtualscreen/`、`VirtualScreenPage.kt`、`VirtualScreenTools.kt`）：
- 虚拟屏按同宽高比缩到宽 **1600px**、DPI 同比例（3392×2400@420 → 1600×1132@198dpi；dp 逻辑尺寸保持 ~1292×914dp），像素量约降到 1/4.5。
- 预览/AI 帧统一 **1280px**（不再有 360px 低质模式）；预览页前台高帧率 32ms ≈30fps，离开预览回到 80ms 低功耗；工具点击/截图后短暂升帧。
- 进入页面先 `prewarm`（提前绑定 Shizuku UserService）；打开虚拟屏时再 `prepare` 已为 0ms。`prepare` 加互斥防止预绑定与打开竞态。
- 预览改为**单一原始指针管线**：DOWN 立即注入、MOVE 连续注入、UP 立即结束；不再用 tap/drag 识别器。移除底部遮挡提示条与旧悬浮胶囊。
- `screenshotJpeg` 默认 1200px/88；虚拟屏页显示 1280px 帧。

**真机实测**（12-17 11:23 / 11:45）：
- `prewarm prepare=READY in 967ms`（藏进挑应用的等待里）；`openApp ok: prepare=0ms create=10~41ms total=76~86ms size=1600x1132@198dpi`；之后是 ChatGPT 自身冷启动。
- 截图：ChatGPT 侧栏/中文文字清晰锐利；在预览里直接点 ChatGPT 搜索图标，立刻进入 “Search chats, files, and projects” 搜索页（单次 tap 生效，无手势延迟）；无顶部遮挡条；无假悬浮球。
- 真实截图保存在本会话临时目录（`C:\tmp\vd2_final.png`、`vd4_before_tap.png`、`vd4_after_search_tap.png`）。

## 2. 聊天页入口与设置信息架构

- 删除聊天输入框上方 `AgentHomePanel`（虚拟屏/语音通话/视频通话/实验室文字入口）。
- 顶栏 actions 顺序：`AgentTopBarStatus`（子智能体计数）→ 设备控制红绿灯 → **虚拟屏**（`PictureInPictureOn`）→ **语音通话**（`Voice`）→ **视频通话**（`Video01`）→ 终端 → 桌面 → 菜单 → 新对话。三个纯 IconButton 无文字，虚拟屏运行中 tint primary；真机截图确认红绿灯与终端之间三个图标。
- 删除 设置→Agent 实验室 的入口、页面、路由（`AgentLabPage.kt` 已删）；设置按内容分发：
  - 设置 → 设备控制 → 虚拟屏 → **虚拟屏与悬浮控制**：虚拟屏状态/打开/停止、鼠标指针悬浮层授权（明确仅指针，不再声称承载灵动岛）、**系统流体云 Live Update 授权状态与跳转**、敏感权限说明、熄屏/后台/唤醒锁。
  - 设置 → 偏好设置 → 通知 → **主动助手**：全部主动设置 + 权限 + 立即检查 + **发送测试提醒**；不再有“追加到最近对话”，改为说明每次新建对话。
  - 设置 → Harness：子智能体深度/并发、向量记忆（始终可见可改）。
  - 聊天抽屉 → 统计 → **用量账本**；设置 → 偏好设置 → 界面偏好 → **字体与自创语言**；设置 → 插件 → **DSH 插件兼容（实验）**。
- 真机验证：顶栏图标可见；主设置无 Agent 实验室；设备控制→虚拟屏与悬浮控制、通知→主动助手页面均打开并显示预期内容；视频图标成功打开 RealtimeCallActivity（摄像头预览正常，未配置 ASR 时显示可读错误页并可返回）。

## 3. 主动通知：新对话、修复找不到、助手身份

**根因**：旧实现把主动消息追加到最后一次 `lastConversationId`（可能尚未落库/已删除），通知点开再带这个 id，故有时找不到；通知标题为 “Air-Ko 想和你聊聊”，使用 Air-Ko 通道/图标，并启动 AgentControlService 的 Air-Ko 控制面。

**修改**：
- `ProactiveEngine.deliver` 每次都 `Conversation.ofId(Uuid.random)` 新建对话，标题 `主动提醒 · HH:mm`，写入助手消息并 `chatService.saveConversation` 落库成功后再发通知；返回新对话 id。`appendToConversation` 字段保留但忽略。
- `ProactiveNotify` 新文件：每个助手独立通知渠道 `<助手名> · 主动提醒`；通知 title = 助手名，subText = 主动提醒（ColorOS 合并显示如 “清饰 · 主动提醒”），large icon = 助手头像（`AssistantAvatarLoader`：Image 本地/远程/data URL、Emoji、名字哈希渐变首字兜底）；用助手头像生成 96px small icon（ColorOS 可强制改回应用图标，见限制）；不设置分组摘要，不启动 AgentControlService；按对话 id 作 tag，多条通知不互覆盖；PendingIntent 用 `airko://proactive/<id>` data + 唯一 requestCode，点开直达该新对话，保存失败则不带旧 id。
- `ProactiveService` 前台服务通知也改为助手名字/头像与独立渠道；不再设置 `proposalPending` / 启动 Air-Ko 控制通知。`ProactiveSettingsPage` 增加「发送测试提醒」（不调用模型）便于真机验证。

**真机实测**（11:39）：点「发送测试提醒」→ `ProactiveEngine` 新建 `9f4f1a3c-f76e-418e-b1e3-5b4e15c692df`，通知 tag 为该 id；通知栏显示 “清饰 · 主动提醒 / 这是一条测试提醒…”；点通知 → 打开标题 “主动提醒 · 11:39” 的新对话，消息正文完整（截图 `proactive_opened2.png`）；抽屉列表新增该对话。原先的 `/data` 会话未被复用。

**ColorOS 限制**：ColorOS 15/17 会强制用应用图标作为通知小图标（dumpsys 里 `oplus_small_icon=Icon(BITMAP 96x96)` 已写入，但 `oplus_smallicon_use_app_icon` 被系统覆盖为 true）。因此通知栏最左侧仍是 Air-Ko 的 Air 图标；助手头像显示在卡片右侧 large icon、助手名字显示在标题，渠道按助手独立。多个通知同时存在时，展开分组仍由系统显示应用名 Air-Ko；这是系统级分组，不改包名/不用 Xposed 无法消除。

## 4. 真灵动岛：接入 Android 16 Live Updates（ColorOS 流体云）

**根因**：旧“灵动岛”是 `TYPE_APPLICATION_OVERLAY` 自绘悬浮胶囊 + 通知，并非系统岛；并且系统对本应用的 `POST_PROMOTED_NOTIFICATIONS` appop 默认是 **ignore**，即使通知带提升字段也不会被提升。

**修改**：
- 删除 `AgentControlService` 里的 `AgentIslandView` 自绘悬浮胶囊/面板与其添加逻辑；`SYSTEM_ALERT_WINDOW` 仅保留给主屏不可触摸鼠标指针。
- `AgentControlService` 常驻通知改为真正 **Live Update**：新渠道 `agent_live_updates_v2`（`IMPORTANCE_DEFAULT`）、`NotificationCompat.ProgressStyle` + ProgressTrackerIcon + 进度段、`setShortCriticalText(chip)`、`setRequestPromotedOngoing(true)`、显式 `android.colorized=false` + `android.requestPromotedOngoing=true` extras、`setOngoing(true)`、`setContentTitle`、无自定义 view、非 group summary、colorized=false；短文本按阶段：`工具/思考中/写回复/待确认/虚拟屏/通话中/使用中`。
- **唯一岛位**：原先聊天生成的 `ChatNotificationManager` 会发 `2002`（另一个 PROMOTED_ONGOING），与 `2011` 叠成两张卡。现改为：`ChatNotificationManager` 只把流式消息提取为阶段摘要（工具名/思考尾/回复尾，约 1s 节流）写入 `AgentControlHub.setRunProgress`；不再发 2002 Live Update（旧 2002 在结束时清理）。`ChatGenerationForegroundService` 不再启动，前台服务生命周期与通知统一由 `AgentControlService` 承担；`ChatService.markRunStarted/Finished` 维护唯一 FGS。完成通知（`chat_completed`）仍保留。
- 通知标题/内容改为助手名 + 阶段 subText + 内容摘要（例：`清饰` / `正在运行工具：eval_javascript` / 工具入参）；动作：`虚拟屏`、`强制打断`（运行中）/`打开 Air-Ko`（空闲）；点卡片默认打开当前活跃对话（无活跃则打开 App）。
- 系统设置联动：`VirtualScreenSettingsPage` 读取 `NotificationManager.canPostPromotedNotifications()`，未开启时红色说明 + 「开启系统流体云（实时活动）」按钮；Intent `Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS`（带本应用包名），失败回退应用通知设置；返回 onResume 刷新。
- 真机已将该 appop 设为 allow（系统设置页「Show Live Updates on Live Alerts」开关打开）；这是用户安装后必须确认的开关，否则只能显示普通常驻通知。

**真机实测**：
- 开启前：`dumpsys notification` 中 2011 无 `PROMOTED_ONGOING`，`appops get ... POST_PROMOTED_NOTIFICATIONS` 为 `ignore`（系统默认）；开启后同一通知出现 `flags=...|PROMOTED_ONGOING` 与 `android.shortCriticalText`，`appops` 为 `allow`。
- 主屏顶部出现系统流体云胶囊（截图 `home_unified_running.png`：`A 思考中`）；点胶囊出现系统 `SeedlingCard`（截图 `unified_expanded.png`），含 `虚拟屏` / `强制打断` 按钮；此前的自绘悬浮球已消失。
- 交互测试 1：虚拟屏运行→胶囊显示 `虚拟屏`→点胶囊→点 `虚拟屏` → 实际打开 Air-Ko 虚拟屏页。交互测试 2：发长文生成→回桌面→胶囊 `思考中`→点开→`强制打断` → 任务结束（日志 `JobCancellationException`，会话停在第 20 段半句，完成通知出现），2011 通知消失。交互测试 3：统一后 `dumpsys notification` 仅 2011 为 `PROMOTED_ONGOING`（2002 不再存在）。
- 对旧版流程的回归：视频通话入口、主动通知、虚拟屏页面与设置页均可正常打开。

## 本轮仍需注意

- ColorOS 会强制应用级通知小图标（见 §3）；流体云胶囊图标也是 Air-Ko 的 `A` 图标（短文本后为阶段名称），不是助手头像；这是系统渲染规则。
- 真流体云依赖系统 per-app 实时活动开关，默认关闭；设置页已给提示与一键跳转；本机已通过 `appops set com.airko.app.debug POST_PROMOTED_NOTIFICATIONS allow` 打开。
- 虚拟屏为 1600px 逻辑宽度 + 198dpi 的性能/清晰度折中，没做“原生 3392px 分辨率”可选开关；若需要可后续加质量档位。
- 主动提醒后台仍在 FGS 常驻通知中显示为助手身份；展开分组由系统加 Air-Ko 应用名。
- 强制打断测试发生在生成接近完成时；取消日志与半句末尾表明生效，但不是启动后 1 秒内的极限时延测试。
- 本轮没有跑真机 automated UI 测试；以上为 adb 操作/截图/dumpsys 手工证据。

## 本轮最终验证/构建（2026-12-17 12:10）

- 单测：`:app:testDebugUnitTest` **600 tests / 0 failed / 10 skipped（75 classes）**；`:ai:testDebugUnitTest` 239 / 0 failed；`:workspace:testDebugUnitTest` 48 / 0 failed / 13 skipped。
- 最终 APK：`gradlew.bat :app:assembleDebug -x :web:buildWebUi` → BUILD SUCCESSFUL；`app/build/outputs/apk/debug/app-universal-debug.apk`（105MB，12:09 构建）、`app-arm64-v8a-debug.apk`（约 90MB）。本轮 web-ui 无改动，沿用已重建静态资源。
- 真机最终冒烟：安装后启动正常；顶栏图标正常；设备控制→虚拟屏与悬浮控制、通知偏好→主动助手页面正常；`发送测试提醒` → 新建对话 `主动提醒 · 12:09` 并从通知点开成功；12:09 新通知渠道 `assistant_proactive_…`（消息）与 `assistant_proactive_service_…`（低优先级常驻服务）分别存在（ColorOS 仍按应用聚合，见限制）；2011 仍是唯一 PROMOTED_ONGOING。

### 收尾补充（12:16）
- 聊天进度上岛现在尊重原有两个开关：`enableNotificationOnMessageGeneration` 与 `enableLiveUpdateNotification` 同时为 true 才请求提升；否则仅显示普通常驻通知（虚拟屏/通话/屏幕控制等敏感状态仍始终上岛）。本机这两项均为 true，已实测 2011 仍 `PROMOTED_ONGOING`。
- 虚拟屏 `RUNNING` 但首帧未到（应用冷启动中）时显示「正在等待应用画面…」加载态，不再是空白。
- 最终 `:app:assembleDebug` 成功；`:app:testDebugUnitTest` 600/0 failed/10 skipped；APK 已刷新到 `takeover/deliverables/`（12:16，universal 105MB / arm64 90MB）。

---

# 2026-12-17 第二批 9 项反馈（v2 全量）

> 基线：上一批（`029dafd`）已真机验证；本批工作树约为 76 个改动文件，**全部已重新串行编译、跑单测、构建 APK、装回 OPPO Pad 4 Pro 真机并逐项点验**（2026-12-17 14:00–14:40）。下面每项都写「实测结论」和「未验证/限制」。

## 1. 虚拟屏：手指直接操作、多屏、分辨率设置

**根因（确认）**：旧 `VirtualScreenPage` 的 `pointerInput(bitmap, displayId)` 把**每帧都变化的新 Bitmap** 当作协程 key；手指按住期间来一帧新画面就会 cancel 掉手势协程，所以只有短促点按可能生效，慢按/拖动会断。旧触摸事件时间基混用 `System.nanoTime()` 与 `System.currentTimeMillis()`，多指/长按也不稳。

**修复/新增**
- `ui/pages/virtualscreen/VirtualScreenPage.kt`：`pointerInput(session.displayId, metrics.width, metrics.height)` 稳定 key + `rememberUpdatedState`（不重启手势协程）；触摸统一 `SystemClock.uptimeMillis()`；手势分发到 `VirtualDisplayManager` 的当前会话。
- `virtualscreen/VirtualDisplayController.kt`、`VirtualScreenTools.kt`、`ShizukuVirtualDisplayService.kt`：多会话模型（`sessions` / `activeId` / `pendingOpens` / `inFlightOpens` / `openScreen(forceNew)` / `stopSession` / `stopAll` / `stopCurrent` / `selectSession`）；AIDL 未改（服务端本来就按 display 映射）；display 名称 `airko-agent-vd-N`；新增 AI 工具 `virtual_screen_list`，所有 `virtual_screen_*` 支持可选 `screen_id`；`open` 支持 `force_new`，`close` 默认只关当前、`all=true` 关全部；`GenerationLoop` 提示词改为多屏清单（含 screen_id / 尺寸 / 当前屏）。
- `virtualscreen/VirtualScreenSettings.kt`（新，独立 prefs `airko_virtual_screen_prefs`）：`resolution_width` = Auto(原生) / 1920 / **1600 默认** / 1280 / 1024 / 960，按屏幕宽高比缩放、DPI 同比例（Pad 3392×2400@420：1600→1600×1132@198，1280→1280×906@158，1920→1920×1358@238…）；`max_sessions` 默认 2，可选 1–4。
- `ui/pages/setting/VirtualScreenSettingsPage.kt` 重写：后台虚拟屏开关、运行状态、打开/停止全部、分辨率选择对话框、最多同时虚拟屏 1–4、刷新。原页的「悬浮窗 / Live Update / 熄屏后台」开关**移到权限中心**（见 §3，避免丢功能）。

**真机实测（新 APK）**
- 修复前基线：旧版 `input swipe 832 356 832 356 350`（350ms 慢按搜索图标）无任何反应；快击有效。
- 修复后：ChatGPT 虚拟屏（1600×1132@198，displayId 12）预览中，模板匹配定位搜索图标 → 快击 (890,488)：预览区 2.04% 像素变化（进入搜索页）；`input -d 12 keyevent 4` 返回后与起始截图 **0.0% 差异**；再 `input swipe 890 488 890 488 350`：**2.04% 变化（与快击同样进入搜索页）→ 慢按已生效**。
- 多屏：点「新建」→ 选 Canta → `dumpsys display` 同时存在 `airko-agent-vd-1`(id 12) 与 `airko-agent-vd-2`(id 13)，均 1600×1132@198；顶部 chip 显示 `ChatGPT`、`Canta`、`已达上限 2`；点 ChatGPT chip 切到 ChatGPT；点「停止当前」后 id 12 消失、Canta 仍在且 chip 只剩 `Canta / 新建`；点「全部停止」后 `airko-agent-vd` 数量 0，回到应用选择页。
- 分辨率：设置页选 `宽 1280 px` → 显示 `当前：1280 px · 1280×906 · 158 dpi · 新会话生效` → 重新开 ChatGPT → displayId 14 为 1280×906@158（native 420→158 同比例）；页内同时确认「最多同时虚拟屏 当前 2 个 · 可选 1–4」。

**限制**：并发上限 1–4（默认 2）；同一应用默认复用既有会话，要多开同应用需 `force_new`/AI 传参；当前只按原生竖屏比例，不提供横屏/旋转选项；没有做多指缩放/长按菜单的额外真机手势测试（点、慢按已验证，代码里仍有长按/滑动/多指路径）。

## 2. 存储管理：AI 沙盒看不到共享目录 + 设备软件打开

**根因（确认）**：`WorkspaceTerminalSession` 生成 proot 参数时把 `workspaceDir/files:/workspace` 写死，没走 `WorkspaceManager.shellFilesDir(root)`；`WorkspaceResidentShellRunner` 复用常驻 AI 会话，共享目录切换后也没有丢弃旧会话（proot 的 `-b` 启动时已固定）。`WorkspaceRepository` 在 `init` 里异步 apply `sharedDir`，存在会话先于绑定建立的竞态。一次性 `ProotShellRunner` 本来是对的。

**修复**
- `workspace/WorkspaceManager.kt`：新增 `WorkspaceRuntimeLayout` + `runtimeLayout(root)`（统一计算 `/workspace` 来源：共享目录优先、否则私有 files；外加 bindMounts）。
- `WorkspaceTerminalSession.kt`：新增纯函数 `buildWorkspaceSessionProotArgs` 使用 layout 绑定；`WorkspaceTerminalSessionManager.kt`：按 `mountKey` 复用/丢弃 AI 会话与预热池。
- `WorkspaceRepository.kt`：新增第 6 个参数 terminalSessionManager，`init` 先 `runBlocking(IO) { dao.getAll() }` 同步 apply sharedDir；`updateSharedDir` 后 `closeWorkspace(root)` 丢弃该工作区 AI/终端/预热会话。`AppModule` / `RepositoryModule` 接线。
- 打开：新增 `ui/pages/setting/LinuxStorageOpen.kt` + `SettingLinuxStoragePage.kt` 每行 `HugeIcons.FileView` 按钮。流程：FileProvider 直出（`res/xml/file_paths.xml` 新增 `external-path`）→ 失败复制 cache → `ACTION_VIEW` + `FLAG_GRANT_READ_URI_PERMISSION` + `ClipData`；MIME 平台 + 文本扩展回退 `text/plain`，未知回退 `application/octet-stream`，无 handler 用 `*/*` 重试；目录用 `WorkspaceDocumentsProvider` 的 directory URI `vnd.android.document/directory`。新增单测 `LinuxStorageOpenTest`、`WorkspaceRuntimeLayoutTest`、`WorkspaceSessionProotArgsTest`。

**真机实测**
- 设备当前工作区 `清饰`：shared_dir=`/storage/emulated/0/Linux`，mode=`bind`。装新 APK 后在**工作区终端**执行 `ls -la /workspace`，输出为共享目录内容：`.airko`、`ENVIRONMENT.md`、`dl_chrome.sh`、`hello_root.txt`(10B)、`hwpdf/`、`letter.html`(8081B)、`sp-cb-textbook/`、`test/`、`test_write_probe.txt`、`zhihu/` —— 不再是旧私有 files 的旧文件。命令输出写到共享盘读取核对（测试文件随后删除）。终端与 AI 共用同一个 `WorkspaceTerminalSessionManager` 的 AI/会话布局，所以 AI 的 `shell` 沙盒同样落到共享目录。
- 文件打开：在存储管理页点 `hello_root.txt` 的「用其他应用打开」→ 系统 Resolver 弹出（Edge / Quick Preview / Documents / 微信读书 / QQ…）→ 选 Quick Preview → `andes.oplus.documentsreader/...TxtPadActivity` 打开 `hello_root.txt`（可读界面的文件名即为它）。
- 文件夹打开：点 `hwpdf` 的「用其他应用打开」→ Resolver（Freenotes / Files / 百度网盘 / 夸克）→ 选 Files → 系统 `com.android.documentsui` 打开。**注意：Files 只停在它自己的首页（Air-Ko 目录可点进去），没有直接进到 hwpdf 子目录**——第三方文件管理器对 directory URI 的支持不一致，这是 best-effort。

**限制**：目录「用其他应用打开」多数管理器只打开首页（见上）；未知类型/无 handler 时按 octet-stream / `*/*` 兜底；直接的 FileProvider 授予以本机实测为准，失败会回退 cache 拷贝（不改变原文件）；未逐一测试每种扩展名。

## 3. 设置整合所有权限 + 一键「全部审查」+ 精简说明

**新增**
- `data/security/GlobalApprovalPolicy.kt`：`GlobalApprovalMode { REVIEW_ALL, FOLLOW_TOOL, ALLOW_ALL }`；`mode(context)/setMode/apply(tools, context)`；`ask_user` 永不覆盖；REVIEW_ALL → 所有非 ask_user 工具 `needsApproval={true}`；ALLOW_ALL → 全 false；FOLLOW_TOOL → 原样。prefs `global_approval_policy` 的 `mode`，默认 FOLLOW_TOOL。
- `ChatToolFactory.createTools` 末尾统一 `GlobalApprovalPolicy.apply(assembleTools(...))`；`GenerationLoop.bindSubagentTools` 保留 `subagent_spawn` 的 `tool.needsApproval`（不再强制 false）；新增 AI 创作工具默认 `needsApproval=true`，会被全局策略覆盖。
- 新 `ui/pages/setting/PermissionsPage.kt`（约 560 行，Route `Screen.Permissions`）：顶部三态 `全部审查 / 跟随单项 / 全部放行`（即用户说的一键开关）；通知与提醒（通知权限、实时活动/流体云、通知使用权）；设备控制（无障碍、悬浮窗、Shizuku、写入安全设置、所有文件访问）；影像与数据（相机、麦克风、日历、使用情况、本地网络）；后台运行（忽略电池优化）；**Agent 运行与熄屏**（空闲自动熄屏、运行时保持亮屏、熄屏/切后台继续运行、运行时持有唤醒锁——即原虚拟屏页被重写后需保留的 `AgentPowerSetting` 4 项，已补回）。每行显示真实状态 + 跳转。
- `SettingPage` 顶部新增「权限与审查」CardGroup（权限中心入口 + 当前模式值）；`SettingDeviceControlPage` 删掉重复 Shizuku 整卡、扩展权限卡与长说明，只留状态/虚拟屏入口/自检/审批/审计等，顶部加「全局审批策略 → 当前模式」。
- 精简说明：权限页每项只有状态；设备控制页删除长段落；设置首页权限入口副标题缩为「权限与全局审批策略」；主动助手副标题缩为「后台主动提醒与检查」；OpenAI 账号卡的 5 条长 bullet 压缩为 3 条、认证方式说明压成一句、登录提示压成一句。

**真机实测**
- 权限页显示：通知权限已允许、实时活动已允许、通知使用权已授权、悬浮窗已允许、Shizuku 已就绪 · root、无障碍服务**未开启**（与 `settings get secure enabled_accessibility_services` 的实际值一致）、写入安全设置未授权（可复制 ADB 命令）、忽略电池优化未忽略、Agent 运行与熄屏 4 个开关均显示。
- 切「全部审查」→ prefs `global_approval_policy.xml` 的 `mode=REVIEW_ALL`，说明变为「所有工具调用都先询问你（提问工具除外）」。回聊天发英文任务让它调用 `get_time_info`：出现「获取时间信息」+「拒绝 / 批准」按钮；点「批准」后执行成功，助手回复「2026年12月17日，星期四，14:14，北京时间。」；随后切回「跟随单项」（prefs=FOLLOW_TOOL）。
- 另测 AI 创作：在「跟随单项」下 `create_skill` 也弹出「批准/拒绝」；批准后生成技能并回复「装好了，weather-brief 技能已启用，从下一轮起可以加载。」（详见 §4）。

**注意**：全局策略在**下一轮**生成生效（in-flight 的工具快照不会热替换）；`ALLOW_ALL` 会放行所有工具（含 AI 创作工具/MCP/设备控制），请只在信任当前对话时用；子智能体的 `subagent_spawn` 仍遵循它自己的单项设置（已修复此前被强制放行的问题）。

## 4. DSH 插件兼容、统一插件/Skills/MCP、商城、AI 创建

**DSH 兼容矩阵（对照本机 DSH 0.3.0-rc.2 源码/文档）**
| 层 | 行为 |
| --- | --- |
| ✅ `SKILL.md`（YAML frontmatter、`whenToUse`、附带文件） | 直接导入为 Air-Ko 技能并启用；`use_skill` 按需加载 |
| 🔄 DSH bundle（`package.json` → `dsh.bundle.patch` → `cordis.patch.yml`；locale meta；`INSTRUCTIONS.md`/`FOR-AI.md`/`AGENTS.md`/`PROMPT.md`；`commands/*.md`、`prompts/*.md`） | 转成提示词插件并自动启用；commands 只是提示词片段，**不是 /斜杠命令** |
| 🔄 `@deepseek-ai/dsh-mcp-client` 的 `streamable-http` + url/headers 行 | 转为 Air-Ko MCP server 并绑定；同 URL/同名复用旧 id 保留 tools/oauth |
| ⛔ Cordis Host JS（index.js/apply/Service）、Client UI（dsh.client/React slots）、`ctx.tools.register`、stdio MCP、`!!js` 动态表达式 | **不执行/不支持**；报告与详情明确标 unsupported；只读静态配置，不假装修好 |
| 🔄 Air-Ko 旧 prompt-pack JSON | 保留兼容，仍转提示词插件 |

**实现**：新 `data/plugin/{DshBundle,DshBundleInstaller,ExtensionCatalog,ExtensionEnablement,ExtensionAuthoring}.kt`；`PluginManifest` 增 `kind/source/sourceUrl/tags/skills/commands/mcpServers/license/importedAt`（旧 JSON 兼容）；`RecommendInstaller` 的 DSH 安装改为委托 `DshBundleInstaller`（统一规则）；`DshCompatPage` 重写为真实矩阵+导入报告；`DshCompat.kt` 升级真 YAML 解析。统一开关 = 更新全部 assistant + 全部已有会话的 `ConversationConfig`（修掉「设置里开了但已有会话快照不生效」）；AI 创建只改当前 assistant+当前会话。
**UI**：`PluginsPage` 重写为顶部 `插件 N / 技能 N / MCP N` 分段 + 搜索 + 每行名称/摘要/右侧 Switch；点行打开本地全屏 `PluginDetailPage`（来源/版本/描述/提示词或技能正文/MCP 配置（headers/OAuth 脱敏）/原始文件/开关/删除/打开来源/跳完整设置）；技能详情加「转为提示词插件」。右下角 `ExtendedFAB「商城」` → 既有 `Screen.RecommendList(kind)`（真实远端索引）；右上「导入」sheet 收拢本地 .md/.json/.zip/.tgz、DSH 兼容说明、URL 提示词 JSON、示例插件；导入完弹报告。插件 tab 底部保留 6 个内置离线 DSH 兼容示例。未新增路由。
**AI 创作工具**（始终注入）：`create_skill(name, description, instructions, when_to_use?, overwrite?)`、`create_plugin(name, description, prompt, version?, author?)`、`create_mcp_server(name, url, transport?=streamable_http|sse, headers?)`（仅 http(s)，拒绝 stdio）；三者 `needsApproval=true`，受全局策略覆盖；`AgentPolicyPrompt` 加第 8 条。

**真机实测**
- 设置→插件：分段显示 `技能 8 / MCP 服务器 2 / 插件 0`（后变 1）；空态有「打开商城」「导入本地文件」；点右下角 FAB → 真的拉取远端（先显示「正在加载推荐内容…」，随后列出 DSH 开放市场 1714 条中的 Archify 架构图 / Mole 磁盘清理 / OpenViking 记忆 / Next AI Draw.io / …，带「DSH 插件 · Air-Ko 移植版 / 自动识别」等标）。数据源是既有 `RecommendSourceRules.defaultSources` 的 DSH Open Market / DSH Market + Anthropic Skills / MCP Registry / builtin；**社区目录，不是 DSH 官方商店**（DSH 本身无默认 index）。
- 选 OpenViking 记忆 → 详情有「Android 兼容性：Air-Ko 移植版」→「下载并安装」→ 安全确认「我已知晓，继续」→ **安装成功：已安装 Air-Ko 移植版「OpenViking」，插件已启用**；`files/plugins/deepseek-openviking.json` 落盘。返回插件页：`插件 1`，列表出现 `OpenViking 1.0.0` + Switch；点名称进详情：已启用说明、来源本地安装、作者、链接、系统提示词正文、原始文件路径。
- AI 创建：见 §3，`create_skill` 经批准后 `files/skills/weather-brief/SKILL.md` 内容正确（YAML `name/description` + 正文），`files/skills/` 由 8 个变 9 个；AI 回复确认已启用。`create_plugin` / `create_mcp_server` 只有单测（`ExtensionAuthoringTest` 7 例）没有逐一点聊天验证。
- 单测：`DshBundleTest 8`、`DshCompatTest 9`（含新增 2）、`ExtensionCatalogTest 4`、`ExtensionAuthoringTest 7`、`RecommendDshTest 6` 全绿；新测试覆盖 bundle/MCP/stdio/JS/!!js/计划、统一目录+开关 union、技能转插件、校验/roundtrip/HTTP MCP 拒绝 stdio。

**限制 / 未验证**：Cordis/Client JS 永不执行；stdio MCP 不支持；`commands/*.md` 不会成为斜杠命令；`!!js` 不求值；远端索引内容可能变化，纯 JS 包会如实失败并给报告；**已安装插件在下一轮生成时注入系统提示词**这点未用真实模型对比验证（只确认详情显示已启用 + 代码链路单测）；MCP 的连接/工具发现未真机验证；统一开关会逐个更新会话 config，会话很多时可能稍慢。

## 5. `/` `@` 彩色调用 UI + 底部圆角胶囊 + 颜色设置

- 新 `ui/components/ai/MentionUi/{MentionTokens,MentionUiPrefs,MentionChips,MentionSettingsSection}.kt` + `MentionUiTest`（拆成 3 个 test class，共 27 例）。`ChatInput.kt`：用 Material3 `TextField(state, outputTransformation)` + `addStyle(SpanStyle(color))` 给 token 着色；输入框下方 `RoundedCornerShape(999.dp)` 长胶囊显示可点 chips（图标、名称、× 移除）；候选弹窗同色；全屏编辑也接入。规则：`/名称`、`@名称`、`/workspace/...`（@ 色）；裸 `/` `@` 不算；URL、`/usr/bin/env` 等不算；含空格名称靠选中时记录的 `PinnedMention` 绑定。
- 设置：设置→偏好设置→界面偏好最底部「提及与调用样式」：预设 `DSH 默认 / CODEX / 自定义`、总开关、实时预览、12 色板 + hex 输入；独立 prefs `mention_ui_prefs`；DSH 默认 `/`=`#0E7490`（青绿）、`@`=`#3B5BDB`（蓝）；Codex 预设另一套深浅色。
- **真机实测**：输入 `/` → 弹「调用」候选（doc-coauthoring、DeepWiki MCP、Context7 MCP、pdf…），点选后输入框文本变 `#0E7490`（像素采样 628 个该色像素；普通文字是 `#252525`），下方出现圆角胶囊，含 `/doc-coauthoring` chip 与「移除 /doc-coauthoring」，点 × 可移除；输入 `@` → 「提及」候选（/workspace 路径、模式注入等），选「创造模式」→ `@创造模式` chip 与 `#3B5BDB` 色（744 个该色像素）。候选可点选；点选不会误发送。

**限制**：颜色只在 Compose 文本渲染层生效（不是系统输入法富文本）；IME 组词态下的实时着色依赖平台，未专门测；已绑定 token 被手工改字后只按文本规则着色（不再高亮整段）；未在不同字体/深色模式下逐一截图核色。

## 6. 用量账本并入统计页

- `StatsPage.kt` 移除「用量账本」入口行，改为在单 `LazyColumn` 底部直接渲染：`UsageLedgerSectionTitle("用量账本")`、`UsageLedgerIntro`、`UsageLedgerTotals`、按来源（`byKind`）、最近请求（`UsageRecentRow`，沿用 summary 的最近 80 条）；`UsageLedgerPage.kt` 重构为共享组件（独立路由保留兼容）。`CostCard` 从历史恢复。
- **真机**：统计页顶部依旧热力图 + 总对话/总消息/输入/输出/缓存/启动次数 + 费用估算；往下滚出现完整用量账本：按来源分区与最近请求（如「主动提问 · 12-17 11:37:28 · DeepSeek V4.1 Flash · 入 305 / 出 6 / 缓存 —」「记忆整理 · …」）。此前入口已不在统计页中。

**限制**：最近记录上限仍是 80 条（原 `RECENT_LIMIT`），所以统计页很长；已按原样保留共享数据，未做分页。

## 7. OpenAI：ChatGPT 账号额度模式

- 新增 `ai/.../openai/{OpenAICodexOAuth,OpenAICodexAuthManager,OpenAICodexModels,CodexAccountAPI}.kt`；`ProviderSetting.OpenAI` 增 `authMode: OpenAIAuthMode=API_KEY`（旧 JSON 默认 API_KEY）；`OpenAIProvider` 在 ACCOUNT 模式把文本请求路由到 `https://chatgpt.com/backend-api/codex/responses`（Codex Responses SSE，去日志拦截器、Bearer access token + chatgpt-account-id + originator/version 头；去掉 temperature/top_p/max_output_tokens；`include` 含 `reasoning.encrypted_content`）；`listModels` 返回 12 个 Codex 预设（`gpt-6.3-astra` … `gpt-5.5`）；余额查询/Embedding/图片在账号模式明确报错并提示切回 API Key。
- OAuth：Authorization Code + PKCE（client_id `app_EMoamEEZ73f0CkXaXp7hrann`、`auth.openai.com/oauth/authorize`、scope `openid profile email offline_access api.connectors.read api.connectors.invoke`、`codex_cli_simplified_flow`、state）；回调 `localhost:1455/auth/callback`（占用时 1457）由 `:oauth` 的 `OAuthLoopbackCallbackServer` + Custom Tabs 处理；token 用 Android Keystore AES-256-GCM 加密存私有 SharedPreferences（不入 Settings/日志/备份明文）；提前 5 分钟自动 refresh，401 强刷重试，退出先清本地再 best-effort revoke 8 秒超时。
- UI（设置→模型与服务→提供商→OpenAI→配置）：官方 OpenAI 才显示「认证方式：API Key / ChatGPT 账号」；账号模式显示「ChatGPT 账号登录」卡片（未登录：登录按钮/等待/取消；已登录：套餐、邮箱、脱敏 account id、access 到期、退出、立即刷新），以及压缩后的额度说明与「账号模式模型」补齐按钮；切换方式/补模型后需点底部悬浮「保存」。
- **真机实测（登录）**：切到「ChatGPT 账号」出现登录卡；点「登录 ChatGPT 账号」→ 系统 Edge Custom Tab 打开 `auth.openai.com/oauth/authorize?response_type=code&client_id=app_EMoamEEZ73f0CkXaXp7hrann&redirect_…`。本机默认网络曾被 OpenAI 返回 `unsupported_country_region_territory`；**用户随后在可用网络环境下用自己的 ChatGPT Plus 账号完成登录**，设置页显示「已登录 / ChatGPT Plus / 账号 ID / access token 有效期至 2026-12-27 14:45」，`模型`页有 `GPT-6.2-Sol`、`GPT-6.3-Astra`（OpenAI provider 2 个模型），`清饰`助手聊天模型选为 `GPT-6.3-Astra`。
- **0.0.11 修复：登录后聊天报 `Invalid content-type: null`**（详见下一小节）。
- 单测：`OpenAICodexOAuthTest` 35 例全过（PKCE 向量、授权 URL、表单/JSON、claims、token 刷新/校验、错误映射、Codex 请求体/头、旧 JSON 兼容等）。
- **限制（务必知悉）**：① 真实账号已跑通「登录 → 文本对话 → 工具调用」（回复与用量由 OpenAI 返回）；但 **token 刷新/401 重试/退出撤销/过期行为、限速 429 的实际处理、其他 Codex 模型可用性、图片输入**仍未实测；② 走的是 Codex CLI 的公开 client_id 与 chatgpt.com 后端，属于逆向/非官方接入，**可能违反 OpenAI 条款、随时可被风控/下线**，有账号风险；③ 协议细节（refresh 用 JSON、localhost vs 127.0.0.1、是否发 OpenAI-Beta、instructions 位置）来自 2026-12-17 查阅的 codex main，服务端可能已不同；④ 账号模式只支持 Codex 文本+工具调用，不支持 embedding/图片/余额查询；⑤ 登录需要支持地区的网络环境（本机默认网络被 `unsupported_country_region_territory` 拒绝）；`allowBackup` 下密文备份到新设备也无法解密（会清掉要求重登）。

### 0.0.11 修复：ChatGPT 账号模式登录后无法聊天（`Invalid content-type: null`）

**现象**：用户登录 ChatGPT Plus 账号后，`清饰` 助手（`GPT-6.3-Astra` / OpenAI 账号模式）发消息，聊天里显示「消息生成失败」：

```
Invalid content-type: null
    at okhttp3.sse.internal.RealEventSource.processResponse(RealEventSource.kt:64)
    at okhttp3.sse.internal.RealEventSource.onResponse(RealEventSource.kt:49)
```

**诊断**：在 `OpenAIProvider` 的账号专用 client 上临时加响应诊断（仅日志），真机复现拿到：`code=200`、`contentType=null`，响应头有 `server: cloudflare`、`x-codex-plan-type: plus`、`x-codex-primary-used-percent: 0` 等；`peekBody` 正文是 `event: response.created` 的 SSE。即 **Codex 账号后端返回 `200 OK` + SSE 正文，但响应头没有 `Content-Type`**；okhttp-sse 的 `RealEventSource` 严格要求 `text/event-stream`，直接抛 `Invalid content-type: null`。API Key 模式的普通 Responses 端点带标准 Content-Type，所以此前只有账号模式坏。

**修复**（`ai/src/main/java/me/rerere/ai/util/SSE.kt`、`ai/.../openai/CodexAccountAPI.kt`）：
- 给项目内已有的 `SSEEventSource` 增加构造/工厂参数 `allowMissingContentType: Boolean = false`；`isEventStream(allowMissing)` 仅在 **显式允许且 Content-Type 缺失** 时按 SSE 处理；缺省仍严格校验，显式非 SSE 类型仍拒绝（不影响其它 provider）。
- `CodexAccountAPI.streamOnce` 改用 `SSEEventSource.factory(client, allowMissingContentType = true)`；删除临时诊断日志；错误处理/401 刷新/429 重试逻辑不变。
- 新增 `ai/src/test/.../util/SSEEventSourceTest.kt` 4 例：无 Content-Type + 允许 → 正常解析 2 个事件；无 Content-Type + 默认 → `Invalid content-type: null`；`application/json` + 允许 → 仍拒绝；`text/event-stream` 正常。

**真机验证（同一 ChatGPT Plus 账号，0.0.11 debug 包）**：
- 发 `hi`（GPT-6.3-Astra / OpenAI）：成功返回「嗨，兮曜。下午好呀。过来，抱一下。」（input 16.6K tokens / output 75 tokens / 8.0s）。
- 发工具调用提示：模型调用 `get_time_info`（中间还按 OpenViking 插件提示做了 `/workspace/viking` shell 操作）并正确回复「It's 3:24:04 PM, Thursday, December 17, 2026 (China Standard Time, UTC+8).」——**账号模式下文本与工具调用均可用**（33.2s / 17.1K 输入 / 42 输出）。
- 单测：`:ai:testDebugUnitTest` **278 tests / 0 failed**（含新增 4 例）。

**仍需注意**：账号模式仍属非官方 Codex 路径（条款/风控风险）；本次只真机验证了 GPT-6.3-Astra 的文本+工具调用，token 自动刷新/401/退出撤销/429 限速未实测；`CodexAccountAPI` 日志里流结束/取消时可能打印一条无害的 `Codex stream failure: IOException`（流已成功完成，不影响结果）。

## 8. 删除提供商里的「推荐提供商」

- `SettingProviderPage.kt`：删掉顶栏推荐按钮、推荐 Sheet、推荐列表及全部 `RECOMMENDED_PROVIDERS` 引用；保留导入/二维码导入、添加自定义、搜索、排序、删除确认。
- 删除 `data/datastore/RecommendedProviders.kt`（全仓已无引用）；`OnboardingPage` 同步移除 `RECOMMENDED_PROVIDERS` 推荐区块，只按 `providers` 搜索列出。
- 保留 `data/recommend`（那是插件/技能/MCP 商城，未动）与 strings 里未再使用的字符串键。
- **真机**：设置→模型与服务→提供商页顶栏只有「返回」和「＋添加」，无推荐提供商入口；Onboarding 不再有推荐区块（代码/编译确认，本轮未重走 onboarding 流程）。

## 9. Harness：Auto / 数字直填，去掉滑块，与子智能体统一 UI

- `data/datastore/Settings.kt`：`HarnessSetting` 新语义 + `HarnessSettingSerializer`（JSON `format:2`；旧格式（无 format）迁移：`maxSteps` 一律 → 0=Auto，其余旧数值保留；新格式 round-trip）。字段：`maxSteps` 0=Auto（不限，默认 0）/>0=单轮步数；`contextTokenBudget` 0=Auto（按模型），>0 直接预算（≥256，不再夹模型上限）；`toolOutputKb` 默认 32、**0=Auto 不截断**、>0=KB 上限（不再夹 256）；`networkRetries` -1=Auto(默认 3)、≥0 自定义（不夹 5）；`subagentMaxDepth` 1（-1=Auto=1，0=禁用，不夹上限）；`subagentMaxActive` 8（-1=Auto=8，0=禁用）；`customEnabled` 保留但不读。解析属性 `maxStepsLimit` / `contextBudgetOverride` / `toolOutputLimitChars` / `effectiveNetworkRetries` / `effectiveSubagentMaxDepth` / `effectiveSubagentMaxActive`。
- `GenerationLoop.kt`：`generateText(maxSteps: Int = 0)`；每轮顶部按「用户数字 > caller 兜底 > null 无上限」解析；`maybeTruncateToolOutput(limitChars: Int?)`（null 不截断）；token 预算新逻辑；重试次数用 `effectiveNetworkRetries`；子智能体深度/活跃数不再 coerce；`bindSubagentTools` 保留 spawn 的 `needsApproval`；错误文案 `Settings -> Harness`。
- `HarnessSettingPage.kt` 重写：**无 Slider、无 customEnabled 开关**；单一 `CardGroup("Agent 循环")` 六行同款 `AutoNumberStepper`（`Auto` FilterChip + 减少/数值/增加 + 点数值弹数字输入框；范围很大）；下方独立的「向量记忆」Switch。`SettingStepper.kt` 保留 `NumberStepper` 并新增 `AutoNumberStepper`。
- 单测：`HarnessSettingTest 8`（旧格式迁移/新格式 roundtrip/边界/Auto 解析）、`GenerationLoopStepLimitTest 4`（步数上限、0=Auto 无上限、输出截断 null 不截断、重试/子智能体解析）全绿。
- **真机**：Harness 页六行：工具循环步数（Auto/不设上限）、上下文 Token 预算（Auto/按模型自动）、工具输出上限（旧值 256 KB）、网络重试（旧值 5 次）、子智能体最大深度（旧值 5 层）、子智能体同时活跃（旧值，下方）；全部是 Auto 按钮 + 步进器，无滑块。点工具输出上限的 `Auto` → 状态变「不截断」（并持久化）。**旧 `customEnabled=true` 的数值（256 KB / 5 次 / 5 层）被保留**；如要完全不限制，把对应行点成 Auto 即可（工具循环步数/上下文预算已默认 Auto）。

**注意**：`MemoryConsolidator` 等后台任务仍会传自己的小步数兜底（例如 32），这只影响后台记忆整理，不影响聊天主循环/子智能体（用户设 Auto=0 时不限制）；向量记忆开关独立保留。

## 其他修复（本轮集成时发现）

- **FloatingWindow 启动崩溃**：装新 APK 首次启动崩溃并进入 SafeMode，栈顶 `FxControl 已被 cancel，不能再操作`（TTS 悬浮窗 `FloatingWindow.kt:35` 在 Activity 销毁竞态里调用 `hide()`）。已对 `show/hide/cancel` 加 `runCatching` 并在 `onDispose` 把 `window` 置空；后续多次强停/重启/安装均正常进主界面。
- 测试环境问题：`WorkspaceSessionProotArgsTest` 在 Windows 大小写不敏感文件系统上 `Linux` 与 `linux` 临时目录冲突 → 改名 `shared-android-dir`；`LinuxStorageOpenTest` KDoc 里 `text/*` 触发 Kotlin 嵌套注释 → 改写。
- 集成时还修了他人代码的编译问题：`DshCompatPage`/`PluginsPage` 的 `Modifier.padding(horizontal=.., top=..)` 非法重载；`DshBundle`/`DshCompat`/`PluginManager` 的 KDoc `/*` 嵌套注释。

## 最终验证 / 构建（2026-12-17 14:35）

| 项 | 结果 |
| --- | --- |
| `:app:compileDebugKotlin -x :web:buildWebUi` | BUILD SUCCESSFUL |
| `:ai:testDebugUnitTest` | **274 tests / 0 failed / 0 skipped（34 classes）** |
| `:app:testDebugUnitTest` | **677 tests / 0 failed / 10 skipped（87 classes）** |
| `:workspace:testDebugUnitTest` | **52 tests / 0 failed / 14 skipped（7 classes）** |
| `:app:assembleDebug -x :web:buildWebUi` | BUILD SUCCESSFUL（14:35） |
| APK | `app/build/outputs/apk/debug/app-universal-debug.apk`（104MB，14:35）；`app-arm64-v8a-debug.apk`（88MB）；x86_64（89MB）。web-ui 本轮无改动，未重建 |
| 真机 | 安装 universal APK 成功；强停/重启/重装后启动到主界面正常（修复 FloatingWindow 后）；上述各页均用 adb + uiautomator + dumpsys + 截图/像素核对验证 |
| 交付副本 | `takeover/deliverables/Air-Ko-v2-universal-debug.apk`、`Air-Ko-v2-arm64-debug.apk`（14:38 刷新） |

**真机上留下的测试状态（供用户知晓）**：从 DSH 商城安装了 OpenViking 记忆插件（已启用）；通过聊天 AI 创建了 `weather-brief` 技能（已启用）；OpenAI 仍为 API Key 模式；审批策略已恢复「跟随单项」；虚拟屏已全部停止、分辨率设为 1280（旧 1600），最多同时 2 个；工具输出上限已从 256 KB 改为 Auto。若不需要这些测试产物，可在插件/技能页删除。

## 本轮未验证 / 必须如实告知的限制

1. **OpenAI 账号登录**：用户已用自己的 ChatGPT Plus 账号真实登录，修复 `Invalid content-type: null` 后 **GPT-6.3-Astra 文本对话 + 工具调用已验证**；token 刷新/401/429/退出撤销/其他模型未实测；该接入是非官方 Codex 客户端路径，有条款与风控风险（详见 §7 与「0.0.11 修复」小节）。
2. **DSH 兼容**只是 T0 导入/转换层：不执行 Cordis Host JS 与 Client UI，不支持 stdio MCP、`!!js`；`commands` 不是斜杠命令；商城是社区目录（DSH 无官方默认商店）。
3. **MCP 新建/连接**、`create_plugin`、`create_mcp_server`、插件提示词对下一轮回答的实际影响未逐一真机验证（有单测/代码链路核对）。
4. **文件夹「用其他应用打开」**在系统 Files 只打开首页（不直达目录）；文件打开已实测成功。
5. **虚拟屏**：点按/350ms 慢按、多屏、切屏、停止当前/全部、分辨率已实测；拖动/长按/多指路径未逐项真机验证；上限 1–4；竖屏比例。
6. **ColorOS 通知**：仍会强制应用小图标并按应用聚合（前一批已述，未变）。
7. **全局审批**：已验证 REVIEW_ALL 弹窗→批准→执行；ALLOW_ALL 未真机验证（单测覆盖）；in-flight 运行不热切换。
8. **统计页**：账本最近 80 条全部展开，页面很长（功能正确，未做折叠/分页）。
9. **Harness**：后台记忆整理仍有自己的小步数兜底（不是聊天主循环）；真机设备保留了旧自定义数值（256KB / 5 次 / 5 层），Auto 可一键解除。


---

## 0.0.11 发布（2026-12-17）

- 版本：`versionCode 11` / `versionName 0.0.11`；发布变体走 `assembleRelease`（`com.airko.app.debug`，debug 签名，可覆盖升级；带 baseline profile）。
- 提交：`main`（fast-forward 自 `feat/airko-v2-all`）→ `072ee77`（ChatGPT 账号 SSE 修复）→ `ec24b16`（0.0.11 版本 / 本文档）→ `dd52575`（README 重写、新增 CHANGELOG 与 docs 索引）；分支 `airko-0.0.11`、tag `airko-0.0.11` 与 `main` 同步为最新文档提交。
- GitHub Release：<https://github.com/Vicyalis/Air-Ko/releases/tag/airko-0.0.11>；附件 `Air-Ko-0.0.11-arm64.apk`（72,207,876 B）、`Air-Ko-0.0.11-universal.apk`（87,284,468 B）；本地副本在 `app/release/`（gitignore）与 `takeover/deliverables/`。
- 发布说明：本次 0.0.11 汇总两轮反馈（W0–W5 大改 + 真机反馈 + 第二批 9 项）+ ChatGPT 账号模式无法聊天的修复（`Invalid content-type: null`），详见本文件。
- 最终验证（0.0.11 构建）：`:ai:testDebugUnitTest` **278 / 0 failed**；`:app:testDebugUnitTest` **677 / 0 failed / 10 skipped**；`:workspace:testDebugUnitTest` **52 / 0 failed / 14 skipped**；`:app:assembleRelease -x :web:buildWebUi -x lintVitalAnalyzeRelease -x lintVitalReportRelease -x lintVitalRelease` BUILD SUCCESSFUL（lintVital 因本机连 Google Maven 超时会卡住，发布构建跳过该网络 lint 任务；release APK 已装回真机验证：versionName 0.0.11 / versionCode 11、启动正常）。
