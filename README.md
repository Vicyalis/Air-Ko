# Air-Ko

Android 上的 LLM 聊天客户端，基于 [RikkaHub](https://github.com/rikkahub/rikkahub)（AGPL-3.0）的衍生分支。

工作区设计参考 [TinyContainer](https://github.com/Cateners/tiny_container)，设备控制参考 [Reticle](https://github.com/Bumfuzzle-app/reticle)，统计计价参考 Reasonix。保留上游全部能力，并在此基础上做了这些改造。

## 核心特性

### 对话

- **悬浮式侧边栏**：VS Code 风格浮层，收起后在对话界面右滑即可拉出；面板左滑、点遮罩或按返回键收起；大屏默认展开、窄屏默认收起。
- **树状分支**：重新生成、编辑重发都会产生可切换的候选分支，历史不会丢。
- **桌面悬浮聊天**：在工作区桌面上点聊天按钮，从顶部拉下悬浮聊天面板；标题可切换历史对话，Pin 默认锁定，取消 Pin 后点桌面即收起。
- **`/` 与 `@` 彩色调用**：输入 `/` 选技能 / MCP / 插件，`@` 选模式注入、Lorebook 或工作区文件；选中项在输入框内按类型着色（DSH 默认青绿 / 蓝，可切 Codex 或自定义色），输入框下方以长圆角胶囊列出已选调用项（可点 × 移除）。颜色在 设置 → 偏好设置 → 界面偏好 → 提及与调用样式 调整。
- 消息导出、收藏、翻译、朗读、全文搜索。

### 助手与提示词

- 助手系统：系统提示词、生成参数、自定义请求头、正则输出替换、任务模型（标题 / 建议 / 翻译 / OCR / 压缩）。
- 提示词注入 / Lorebook、技能（SKILL.md，按需加载）。
- **插件 / 技能 / MCP 统一管理**：设置 → 插件 一页三段（插件 / 技能 / MCP 服务器），列表带右侧开关，点名称查看详情（来源、版本、提示词/正文/配置、原始文件），可删除或跳完整设置；开关同步全部助手与已有会话。右下角「商城」接入 DSH Open Market、DSH Market、Anthropic Skills、MCP Registry 等真实目录，可下载安装；也支持导入本地 SKILL.md / 提示词 JSON / DSH 插件包（zip、tgz）与内置离线示例。
- **应用语言**：跟随系统，或手动选择简体中文、繁體中文、English、日本語、한국어、Русский、العربية。

### 模型与工具

- 多服务商：OpenAI 兼容（Chat Completions / Responses）、Anthropic、Google，支持自定义 Base URL、Header、代理与多 Key 轮换；内置 OpenCode Go 订阅预设（`https://opencode.ai/zen/go/v1`）。
- **OpenAI ChatGPT 账号模式**：官方 OpenAI 可在 认证方式 里选「ChatGPT 账号」（OAuth PKCE 登录，走 Codex 后端，消耗 ChatGPT 订阅额度，令牌用 Android Keystore 加密）。当前网络地区若被 OpenAI 拒绝（`unsupported_country_region_territory`）则无法登录；该模式仅支持 Codex 文本对话与工具调用，Embedding/图片/余额查询请用 API Key。
- MCP：SSE / Streamable HTTP 传输、OAuth 授权、工具审批与调用。
- 联网搜索：19 家服务商，可自建 SearXNG 或接入自定义 JS 引擎。

### Linux 工作区与桌面

- proot 沙箱 Linux，仅保留 Ubuntu 24.04 与 Debian 12 两种发行版，内置终端、文件管理与包管理器。
- **桌面方案**：仅 code-server（浏览器里的 VS Code）与「不启用桌面」；桌面按需安装在 rootfs 内，不需要时只保留终端。
- 桌面**默认全屏**、**点击即开**；可设置启动时直接进入桌面 / 终端，并选择具体工作区。
- 工作区文件区可指向 Android 真实目录（绑定挂载或符号链接）；支持选择文件/文件夹导出到任意本地目录。

> 当前范围（W0 范围重置）：已彻底移除快捷消息与 SSH 远程主机；桌面只保留 code-server 与「不启用桌面」，
> 发行版只保留 Ubuntu 24.04 与 Debian 12，不再提供其它桌面或自定义方案。旧数据不会导致崩溃：
> 已移除的桌面会回退为「不启用桌面」，旧备份里已移除的发行版会回退为 Ubuntu，旧工作区文件不会自动删除。

### 手机与语音

- 设备控制：无障碍 + Shizuku，支持逐项审批、工作区「允许全部命令」、通知栏显示控制状态并可强制暂停本次对话。
- 语音：5 家 ASR、12 家 TTS，支持语音模式与自动朗读。
- **虚拟屏（Shizuku/Sui）**：在后台虚拟屏运行另一个 App，不占用主屏；AI 用 `virtual_screen_*` 工具（截图、点按、滑动、长按、输入、按键、等待、开关屏）通过实时画面 + 坐标操作。**最多同时 1–4 块虚拟屏**（默认 2 个），顶部 chip 切换当前屏，AI 工具可带 `screen_id` 操作指定屏、也可 `virtual_screen_list` 查看；手指可直接在预览上点按/慢按/拖动操作（修复了按住时被新帧取消手势的问题）。**入口在聊天页右上角**虚拟屏图标，设置入口在 设置 → 设备控制 → 虚拟屏与悬浮控制；分辨率可选 Auto(原生) / 1920 / 1600(默认) / 1280 / 1024 / 960（DPI 同比例，新会话生效），设置保存在独立 prefs。需 Shizuku 授权，部分 App 可能拒绝虚拟屏。
- **Agent 控制面 / 系统流体云**：任务运行时通过 Android 16 **Live Updates** 常驻通知（ProgressStyle + `shortCriticalText` + `requestPromotedOngoing`）展示，ColorOS 16/17 会显示为真正的系统**流体云胶囊与卡片**（不是悬浮球）。胶囊文本随阶段显示「工具 / 思考中 / 写回复 / 待确认 / 虚拟屏 / 通话中」，卡片带**「虚拟屏」「打开 Air-Ko / 强制打断」**按钮；点卡片打开当前对话。虚拟屏运行/通话/屏幕控制/麦克风/摄像头等敏感状态会合并显示在卡片状态行。**首次使用需在系统设置里打开「Show Live Updates on Live Alerts / 在实时活动上显示」**（系统默认关闭；设置 → 权限与审查 → 通知与提醒 → 实时活动 会显示状态并提供跳转按钮）。悬浮窗权限现在只用于主屏**鼠标指针**，不再承载胶囊/面板。
- **子智能体**：`subagent_spawn/result/cancel/list`，独立任务可并行/后台执行；顶栏和首页显示运行/后台数量；默认最多 1 层、8 个活跃（可调），子智能体不能绕过需用户审批的操作。
- **实时通话（实验）**：聊天页入口启动独立全屏语音/视频通话；连续流式 ASR → 当前模型 → TTS，视频时每句话附带最新摄像头画面。当前不是 Provider 原生 Realtime/WebRTC 全双工，真机效果需实测。
- **主动提问/提醒（实验，默认关）**：入口在 设置 → 偏好设置 → 通知偏好 → 主动助手；授予通知使用权（可选读取无障碍屏幕文字）后，后台按间隔让 fast model 判断是否值得主动提醒，带冷却/每小时上限/静默时段。**每条主动提醒都会新建一个独立对话**并写入助手消息，通知点开直达该新对话（不再猜 `lastConversationId`，修复点开找不到）；通知渠道、标题、large icon 都使用**助手自己的名字与头像**（如「清饰 · 主动提醒」），与 Air-Ko 控制通知分开；页内提供「发送测试提醒」便于验证（ColorOS 会强制用应用图标作为通知栏最左侧小图标，助手头像会显示在卡片右侧/状态栏通知图标位）。
- **长任务**：取消内建步数/工具调用上限；断线 429/5xx（含流式）、混合审批工具批、system/注入裁剪、上下文被中断消息等问题已修复；流式生成每 2s 增量落库。进程被杀后不会自动续跑正在生成的一轮（无 DSH 式 durable run/resume）。
- **用量账本（已并入统计页）**：按 DSH 口径逐请求记录 Provider 原始用量（主循环每步/重试、标题、建议、压缩、记忆、主动、子智能体）；缺失计数不造 0，不做价格/账单合并；内容直接显示在聊天抽屉 → 统计 页底部（总量、按来源、最近请求），不再单设入口。翻译/OCR 等个别后台调用尚未全部入账。
- **字体与自创语言**：上传 TTF/OTF/TTC 并写描述，AI 可通过 `font_library/font_use/font_reset` 理解并按需切换聊天字体；可维护自创语言/文字说明与示例，供 AI 解读。
- **向量记忆（实验）**：设置 → Harness 开启后，用本地哈希特征向量按当前消息检索相关记忆片段附加到提示；非语义 embedding、不持久化索引。
- **DSH 插件兼容**：设置 → 插件 → 右上「DSH 兼容说明」有兼容矩阵与导入入口。支持 DSH `SKILL.md`（YAML frontmatter 直接变技能）、DSH bundle（package.json / cordis.patch.yml 里的指令转提示词插件、`dsh-mcp-client` 的 streamable-http 转 MCP）、prompt pack JSON、zip/tgz。**不执行 Cordis Host/Client JS，不支持 stdio MCP 与 `!!js` 动态表达式**；`commands/*.md` 只作提示词片段，不会变成斜杠命令。
- **聊天里让 AI 创建扩展**：AI 可用 `create_skill` / `create_plugin` / `create_mcp_server`（均需用户批准）创建技能、提示词插件或远程 MCP（仅 http(s)），从下一轮起生效。
- **字体与自创语言入口**：设置 → 偏好设置 → 界面偏好设置 → 字体与自创语言。
- **熄屏/后台设置**：设置 → 权限与审查 → Agent 运行与熄屏 可选择空闲时是否允许自动熄屏、运行中是否保持亮屏、熄屏/切后台后是否继续运行，以及是否额外持有 CPU 唤醒锁（更耗电）；关闭"后台继续"时熄屏会停止当前 Agent。
- **权限与审查**：设置顶部「权限与审查」集中管理通知/实时活动/通知使用权、无障碍、悬浮窗、Shizuku、写入安全设置、所有文件访问、相机/麦克风/日历/使用情况/本地网络、忽略电池优化等权限的真实状态与跳转；顶部三态「全部审查 / 跟随单项 / 全部放行」可一键决定所有工具调用是否先询问。设备控制页已精简为状态、虚拟屏入口、自检、审计与审批。

### 统计与数据

- 统计与花费：热力图、对话/消息/Token 统计、费用估算（定点金额 1e-9、缓存节省、覆盖率提示、自定义模型价格）与**用量账本**（按来源、最近请求）同页。
- 备份 / 恢复，WebDAV 与 S3 同步；可选导出「终端信息」（发行版 + 桌面方案 + 工作区文件），导入后自动下载同款终端与桌面并显示恢复进度（旧备份里已移除的发行版 / 桌面回退为 Ubuntu / 不启用桌面）。

### Harness

- **可调 Harness（Auto 或数字）**：设置 → Harness 里统一为 6 行 `Auto` + 数字步进/直接输入（无滑块），依次为工具循环步数、上下文 Token 预算、工具输出上限、网络重试、子智能体最大深度、子智能体同时活跃。`Auto` = 不限制/按模型自动/默认值（步数 Auto 即无上限、输出上限 Auto 即不截断）；也可填任意数字。旧设置会自动迁移（旧 maxSteps 迁移为 Auto，其余旧数值保留）。
- **向量记忆**独立开关仍在该页；后台记忆整理任务仍有自己的小步数兜底，不影响聊天主循环。

> 详细实施矩阵、验证命令、已知限制与待真机验证项见 [`docs/Air-Ko-v2-实施记录.md`](docs/Air-Ko-v2-实施记录.md)。

## 下载

到 [Releases](../../releases) 下载 APK：

| 文件 | 适用场景 |
| --- | --- |
| `Air-Ko-<版本>-arm64.apk` | 绝大多数现代手机（推荐，体积小） |
| `Air-Ko-<版本>-universal.apk` | 不确定设备架构时使用（体积大） |

> 当前发布为 **debug 签名构建**（包名 `com.airko.app.debug`），可直接安装体验，与上游 RikkaHub 可共存。
> 自行构建 release 版需要自备签名密钥（见下文）。

## 构建

环境要求：JDK 17+（CI 使用 JetBrains Runtime 21）、Android SDK（compileSdk 37）、Node 22 + pnpm 11（web-ui 前端子构建需要）。

```shell
# Debug 构建（产出 app/build/outputs/apk/debug/）
./gradlew assembleDebug

# Release 构建（需要签名配置）
./gradlew assembleRelease
```

签名配置写在仓库根目录的 `local.properties`（该文件不随仓库分发）：

```properties
storeFile=app.key
storePassword=你的密码
keyAlias=你的别名
keyPassword=你的密码
```

其中 `storeFile` 相对 `app/` 模块目录解析（即 keystore 放在 `app/app.key`）。

## 许可与致谢

- 本项目基于 [RikkaHub](https://github.com/rikkahub/rikkahub)，遵循 **AGPL-3.0**，保留原项目的版权与许可（见 `LICENSE` 与 `LICENSES/`）；
- 衍生版与上游项目无关，问题请在本仓库反馈；
- 本仓库不包含任何 API Key；模型调用的费用与数据边界由你与服务商之间的协议决定。

## 安全提示

设备控制依赖无障碍服务与 Shizuku，可对手机执行真实操作；请只在信任的模型与提示词下开启，
并善用「设备控制 → 审计」页复核每一次操作记录。
