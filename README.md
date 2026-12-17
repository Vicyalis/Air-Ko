# Air-Ko

**Android 上的本地 AI Agent 工作台**：把多模型聊天、Linux 沙盒（proot）、虚拟屏、设备控制与插件生态装进一台手机或平板。

基于 [RikkaHub](https://github.com/rikkahub/rikkahub)（AGPL-3.0）的衍生分支；工作区设计参考 [TinyContainer](https://github.com/Cateners/tiny_container)，设备控制参考 [Reticle](https://github.com/Bumfuzzle-app/reticle)，统计计价参考 Reasonix。保留上游全部能力，并在此基础上做了大量 Agent 工作台改造。

**最新版本：[0.0.11](https://github.com/Vicyalis/Air-Ko/releases/tag/airko-0.0.11)**（2026-12-17） · [更新日志](CHANGELOG.md) · [实施与验证记录](docs/Air-Ko-v2-实施记录.md) · [文档索引](docs/README.md)

## 0.0.11 更新亮点

- **虚拟屏支持多屏**：最多同时 1–4 块（默认 2），顶部 chip 切换当前屏，AI 工具可用 `screen_id` 操作指定屏；手指点按 / 慢按 / 拖动直接生效；分辨率可选 Auto（原生）/ 1920 / 1600 / 1280 / 1024 / 960，DPI 同比例。
- **权限与审查中心**：设置顶部集中所有权限的真实状态与跳转；三态全局审批（全部审查 / 跟随单项 / 全部放行）一键切换；精简大量冗余说明。
- **插件 / 技能 / MCP 统一页**：一页三段、右侧开关、点名称看详情；右下角「商城」接入 DSH 社区目录；支持 DSH 插件包导入；聊天中可让 AI 创建技能 / 插件 / MCP。
- **Harness 改版**：工具循环步数、上下文 Token 预算、工具输出上限、网络重试、子智能体深度 / 并发统一为「Auto 或填数字」，去掉滑块。
- **`/` `@` 彩色调用**：输入框内 token 按类型着色 + 底部圆角胶囊 chips；支持 DSH / Codex 预设与自定义颜色。
- **OpenAI ChatGPT 账号模式**：OAuth 登录，用 ChatGPT 订阅额度走 Codex 后端（需支持地区；非官方接入，见限制）；修复了登录后因响应缺少 `Content-Type` 导致的「无法聊天」。
- **工作区与存储**：修复共享目录与 AI 沙盒不一致（AI/终端可见并可打开共享文件）；存储管理里的文件可直接用平板上已安装的应用打开。
- 用量账本并入统计页；新增子智能体、主动提醒、实时通话、字体与自创语言、向量记忆；修复长对话打开崩溃、断流重试、审批中断等问题。

完整双语更新日志见 [CHANGELOG.md](CHANGELOG.md)；逐项根因、代码位置、真机验证与限制见 [实施与验证记录](docs/Air-Ko-v2-实施记录.md)。

## 核心功能

### 对话与输入

- 多模型对话：OpenAI 兼容（Chat Completions / Responses）、Anthropic、Google；支持自定义 Base URL、Header、代理与多 Key 轮换；内置 OpenCode Go 订阅预设。
- 助手系统：系统提示词、生成参数、自定义请求头、正则输出替换、任务模型（标题 / 建议 / 翻译 / OCR / 压缩）、提示词注入 / Lorebook、技能（SKILL.md 按需加载）。
- 悬浮式侧边栏、树状分支（重新生成 / 编辑重发保留候选）、消息收藏 / 导出 / 翻译 / 朗读 / 全文搜索、桌面悬浮聊天。
- **`/` `@` 候选与彩色调用**：`/` 选技能 / MCP / 插件，`@` 选模式注入 / Lorebook / 工作区文件；选中后在输入框内着色并在下方以长圆角胶囊显示，可点 × 移除。颜色在 设置 → 偏好设置 → 界面偏好 → 提及与调用样式 调整。
- 应用语言：跟随系统，或手动选择简体中文、繁體中文、English、日本語、한국어、Русский、العربية。

### AI Agent：设备控制与虚拟屏

- **设备控制**：无障碍 + Shizuku 提供的屏幕读取、点击、滑动、输入、按键、通知等工具；通知栏显示控制状态并可强制打断；支持逐项审批与操作审计、工作区「允许全部命令」。
- **虚拟屏（Shizuku / Sui）**：在后台虚拟屏运行另一个 App，不占用主屏；AI 用 `virtual_screen_*` 工具（截图、点按、滑动、长按、输入、按键、等待、开关屏、列表）通过实时画面 + 坐标操作；最多同时 1–4 块，`screen_id` 指定屏；手指可直接在预览上操作。入口：聊天页右上角虚拟屏图标；设置：设备控制 → 虚拟屏与悬浮控制。需 Shizuku 授权，部分 App 可能拒绝虚拟屏。
- **系统流体云 / Live Updates**（Android 16+，ColorOS 16/17）：任务运行时以系统实时活动胶囊 + 卡片展示（工具 / 思考中 / 写回复 / 待确认 / 虚拟屏 / 通话中），卡片带「虚拟屏」「打开 Air-Ko / 强制打断」；点卡片打开当前对话。**首次使用需要在系统设置里打开「Show Live Updates on Live Alerts / 在实时活动上显示」**（设置 → 权限与审查 → 通知与提醒 → 实时活动 可查看状态并跳转）。
- **子智能体**：`subagent_spawn / result / cancel / list`，独立任务可并行 / 后台执行；顶栏与首页显示运行数量；默认最多 1 层、8 个活跃（可在 Harness 调整）；子智能体不能绕过需用户审批的操作。
- **主屏鼠标指针**：悬浮窗权限仅用于主屏鼠标指针，不再承载胶囊 / 面板。

### Linux 工作区与桌面

- proot 沙箱 Linux，仅保留 **Ubuntu 24.04** 与 **Debian 12** 两种发行版，内置终端、文件管理与包管理器。
- 桌面只保留 **code-server**（浏览器里的 VS Code）与「不启用桌面」；桌面按需安装在 rootfs 内，默认全屏、点击即开；可设置启动时直接进入桌面 / 终端。
- 工作区文件区可指向 Android 真实目录（绑定挂载或符号链接）；**修复了切换共享目录后 AI 沙盒 / 终端仍看到旧私有文件的问题**，存储管理中的文件行新增「用其他应用打开」（直接交给设备上已安装的应用）。
- 当前范围（W0 范围重置）：已彻底移除快捷消息与 SSH 远程主机；旧数据自动兼容（旧桌面回退「不启用桌面」，旧发行版回退 Ubuntu，旧工作区文件不删除）。

### 模型、工具与扩展

- **OpenAI ChatGPT 账号模式**：官方 OpenAI 可在「认证方式」里选「ChatGPT 账号」（OAuth PKCE 登录，走 Codex 后端，消耗 ChatGPT 订阅额度，令牌由 Android Keystore 加密）。需支持地区的网络环境；仅支持 Codex 文本对话与工具调用，Embedding / 图片 / 余额查询请用 API Key。当前为非官方 Codex 客户端接入，存在条款与风控风险。
- **MCP**：SSE / Streamable HTTP 传输、OAuth 授权、工具审批与调用。
- **联网搜索**：19 家服务商，可自建 SearXNG 或接入自定义 JS 引擎。
- **插件 / 技能 / MCP 统一管理**：设置 → 插件 一页三段（插件 / 技能 / MCP 服务器），列表带右侧开关，点名称查看详情（来源、版本、提示词 / 正文 / 配置、原始文件）；开关同步全部助手与已有会话。右下角「商城」接入 DSH Open Market、DSH Market、Anthropic Skills、MCP Registry 等真实目录；也支持导入本地 SKILL.md / 提示词 JSON / DSH 插件包（zip、tgz）与内置离线示例。
- **DSH 插件兼容**：支持 DSH `SKILL.md`（YAML frontmatter）、DSH bundle（`package.json` / `cordis.patch.yml` 的指令转提示词插件、`dsh-mcp-client` 的 streamable-http 转 MCP）、prompt pack JSON。**不执行 Cordis Host / Client JS，不支持 stdio MCP 与 `!!js` 动态表达式**；`commands/*.md` 只作提示词片段，不会变成斜杠命令。
- **聊天里让 AI 创建扩展**：`create_skill` / `create_plugin` / `create_mcp_server`（均需用户批准；本机「全部放行」下会直接执行），从下一轮起生效。

### 主动、语音与记忆（实验）

- **主动提问 / 提醒（默认关）**：设置 → 偏好设置 → 通知偏好 → 主动助手；授予通知使用权（可选读取无障碍屏幕文字）后按间隔让 fast model 判断是否值得提醒。每条提醒都会新建独立对话并从通知直达；通知渠道 / 标题 / large icon 使用助手自己的名字与头像（如「清饰 · 主动提醒」）；页内提供「发送测试提醒」。
- **实时语音 / 视频通话**：连续流式 ASR → 当前模型 → TTS，视频时每句话附带最新摄像头画面；当前不是 Provider 原生 Realtime / WebRTC 全双工。
- **字体与自创语言**：上传 TTF / OTF / TTC 并写描述，AI 可通过 `font_library / font_use / font_reset` 理解并按需切换聊天字体；可维护自创语言 / 文字说明与示例。
- **向量记忆**：设置 → Harness 开启后，用本地哈希特征向量按当前消息检索相关记忆片段附加到提示；非语义 embedding、不持久化索引。

### 长任务、权限与 Harness

- **权限与审查**：设置顶部「权限与审查」集中管理通知 / 实时活动 / 通知使用权、无障碍、悬浮窗、Shizuku、写入安全设置、所有文件访问、相机 / 麦克风 / 日历 / 使用情况 / 本地网络、忽略电池优化、Agent 运行与熄屏（空闲自动熄屏 / 运行保持亮屏 / 熄屏继续运行 / 唤醒锁）等权限与状态；顶部三态「全部审查 / 跟随单项 / 全部放行」一键决定所有工具调用是否先询问。
- **Harness（Auto 或数字）**：设置 → Harness 共 6 行统一控件（无滑块）：工具循环步数、上下文 Token 预算、工具输出上限、网络重试、子智能体最大深度、子智能体同时活跃。`Auto` = 不限制 / 按模型自动 / 默认值；也可直接填数字。旧设置会自动迁移（旧 `maxSteps` → Auto，其余旧数值保留）。
- **长任务**：取消内建步数 / 工具调用数上限；流式 429/5xx 自动重试；混合审批工具批按原序执行；流式生成每 2s 增量落库；进程被杀后不会自动续跑正在生成的一轮。

### 统计与数据

- **统计与花费**：热力图、对话 / 消息 / Token 统计、费用估算（定点金额 1e-9、缓存节省、覆盖率提示、自定义模型价格）与**用量账本**（按来源、最近请求）同页；用量账本已并入统计页（原独立入口移除）。
- **用量账本**：按 DSH 口径逐请求记录 Provider 原始用量（主循环每步 / 重试、标题、建议、压缩、记忆、主动、子智能体）；缺失计数不造 0，不做价格 / 账单合并。翻译 / OCR 等个别后台调用尚未全部入账。
- **备份 / 恢复**，WebDAV 与 S3 同步；可选导出「终端信息」（发行版 + 桌面方案 + 工作区文件），导入后自动下载同款终端与桌面并显示恢复进度。

## 下载与安装

到 [Releases](https://github.com/Vicyalis/Air-Ko/releases) 下载 APK（当前最新 [0.0.11](https://github.com/Vicyalis/Air-Ko/releases/tag/airko-0.0.11)）：

| 文件 | 大小 | 适用场景 |
| --- | --- | --- |
| `Air-Ko-0.0.11-arm64.apk` | ~69 MB | 绝大多数现代手机 / 平板（推荐，体积小） |
| `Air-Ko-0.0.11-universal.apk` | ~84 MB | 不确定设备架构时使用（体积大） |

- 需要 **Android 8.0+**（minSdk 26）；系统流体云 / 实时活动需要 Android 16+ 且系统支持（ColorOS 16/17 已适配）。
- 发布包由 **release 变体**构建（带 baseline profile），沿用 **debug 签名**、包名 `com.airko.app.debug`：可直接覆盖安装旧版，与上游 RikkaHub 共存。
- 旧版本（0.0.10 及更早）同样在 Releases 中；更新日志见 [CHANGELOG.md](CHANGELOG.md)。

## 构建

环境要求：JDK 17+、Android SDK（compileSdk 37）、Node 22 + pnpm 11（`web-ui` 前端子构建需要）。

```shell
# Debug 构建（产出 app/build/outputs/apk/debug/）
./gradlew assembleDebug

# Release 变体（产出 app/build/outputs/apk/release/；沿用 debug 签名 + .debug 包名）
./gradlew :app:assembleRelease
```

- 发布用的签名在 `app/build.gradle.kts` 的 `buildTypes.release.signingConfig` 中指定（当前为 `signingConfigs.getByName("debug")`）。如需使用自有密钥：把该行改为 `signingConfigs.getByName("release")`，并在根目录 `local.properties` 填入 `storeFile / storePassword / keyAlias / keyPassword`（`storeFile` 相对 `app/` 解析）。
- 无 Google Maven 网络环境时 `lintVital` 可能长时间等待；可加 `-x lintVitalAnalyzeRelease -x lintVitalReportRelease -x lintVitalRelease` 跳过（不影响 APK 产物）。`web-ui` 无改动时可加 `-x :web:buildWebUi`。
- 本项目在 Windows 上使用 JDK 17 构建；不要求使用仓库根目录的 `gradlew`（WSL 无 Java 时请用 Windows 的 `gradlew.bat`）。

## 文档

- [CHANGELOG.md](CHANGELOG.md) — 各版本更新日志（0.0.11 起为双语）
- [docs/Air-Ko-v2-实施记录.md](docs/Air-Ko-v2-实施记录.md) — 2026-12 两轮反馈的逐项实施、根因、真机验证与限制（0.0.11）
- [docs/benchmarks-0.0.10.md](docs/benchmarks-0.0.10.md) — 性能基准记录
- [docs/references/chat-generation-pipeline.md](docs/references/chat-generation-pipeline.md) — 聊天生成管线参考
- [docs/README.md](docs/README.md) — 文档索引

## 已知限制

- **OpenAI 账号模式**：非官方 Codex 客户端接入（公开 client_id + chatgpt.com 后端），可能违反 OpenAI 条款、存在账号风控 / 下线风险；需支持地区的网络环境（本机默认网络被 `unsupported_country_region_territory` 拒绝）；仅支持 Codex 文本 + 工具调用，不支持 Embedding / 图片 / 余额查询；token 自动刷新 / 401 重试 / 429 限速 / 退出撤销未完整真机验证。
- **DSH 兼容**只是导入 / 转换层：不执行 Cordis Host / Client JS，不支持 stdio MCP 与 `!!js`；`commands` 不是斜杠命令；商城是社区目录（DSH 无官方默认商店），索引内容可能变化，纯 JS 包会明确失败。
- **虚拟屏**需 Shizuku 授权，部分 App 可能拒绝虚拟屏；上限 4 屏；当前按竖屏比例缩放；拖动 / 长按 / 多指未逐项真机验证。
- **ColorOS** 会强制用应用图标作为通知小图标并按应用聚合（助手头像显示在卡片右侧 / 状态栏图标位）；系统流体云需在系统设置开启实时活动。
- **存储管理**文件夹「用其他应用打开」在系统 Files 只打开首页（文件打开已实测成功）；未知类型按 octet-stream 兜底。
- **主动提醒 / 实时通话 / 向量记忆**为实验功能；实时通话不是 Provider 原生 Realtime / WebRTC 全双工。
- 进程被杀后不会自动续跑正在生成的一轮（无 DSH 式 durable run / resume）。
- 详情与逐条验证证据见 [docs/Air-Ko-v2-实施记录.md](docs/Air-Ko-v2-实施记录.md)。

## 许可与致谢

- 本项目基于 [RikkaHub](https://github.com/rikkahub/rikkahub)，遵循 **AGPL-3.0**，保留原项目的版权与许可（见 `LICENSE` 与 `LICENSES/`）。
- 衍生版与上游项目无关，问题请在本仓库反馈。
- 本仓库不包含任何 API Key；模型调用的费用与数据边界由你与服务商之间的协议决定。

## 安全提示

设备控制依赖无障碍服务与 Shizuku，可对手机执行真实操作；虚拟屏、屏幕读取、麦克风 / 摄像头等能力可被 Agent 调用。
请只在信任的模型与提示词下开启，并善用「设置 → 权限与审查」的全局审批与「设备控制 → 审计」复核每一次操作记录。
