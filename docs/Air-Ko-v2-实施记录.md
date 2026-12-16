# 2026-12-16 实施记录：W0–W5（"直接全部做完"）

> 基线：`main @ fd1e611`（0.0.10）→ 工作分支 `feat/airko-v2-all`，实现提交 **`d465548`**（未 push）。
> 相关设计稿：`takeover/designs/2026-12-16-w0-scope-reset.md`、`takeover/designs/2026-12-16-w1-trust-fixes.md`。
> **注意：本机没有连接 Android 设备/模拟器**；下列实现通过了编译与 JVM 单测，但虚拟屏、悬浮胶囊、Shizuku、摄像头/麦克风、真机 IME、Room 34→35 迁移等必须在真机/模拟器上实机验证后才能算"发布就绪"。文中逐项标注已验证与未验证。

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
