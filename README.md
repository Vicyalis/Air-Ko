# Air-Ko

Android 上的 LLM 聊天客户端，基于 [RikkaHub](https://github.com/rikkahub/rikkahub)（AGPL-3.0）的衍生分支。

工作区设计参考 [TinyContainer](https://github.com/Cateners/tiny_container)，设备控制参考 [Reticle](https://github.com/Bumfuzzle-app/reticle)，统计计价参考 Reasonix。保留上游全部能力，并在此基础上做了这些改造。

## 核心特性

### 对话

- **悬浮式侧边栏**：VS Code 风格浮层，收起后在对话界面右滑即可拉出；面板左滑、点遮罩或按返回键收起；大屏默认展开、窄屏默认收起。
- **树状分支**：重新生成、编辑重发都会产生可切换的候选分支，历史不会丢。
- **临时对话**：一键开始，不写入聊天记录，退出即清理。
- **桌面悬浮聊天**：在工作区桌面上点聊天按钮，从顶部拉下悬浮聊天面板；标题可切换历史对话，Pin 默认锁定，取消 Pin 后点桌面即收起。
- **`/` 与 `@` 候选**：输入 `/` 选技能 / MCP / 插件并启用，输入 `@` 选模式注入、Lorebook 或工作区文件。
- 消息导出、收藏、翻译、朗读、全文搜索。

### 助手与提示词

- 助手系统：系统提示词、生成参数、自定义请求头、正则输出替换、任务模型（标题 / 建议 / 翻译 / OCR / 压缩）。
- 提示词注入 / Lorebook、技能（SKILL.md，按需加载）。
- **插件**：JSON 提示词包，启用后追加到系统提示词；支持从 URL 安装。内置 DeepSeek 生态商店（Archify、DSH Desktop、OpenViking 等），并接入 DSH Open Market 与 DSH 目录：可浏览详情、下载安装技能包/指令包，Air-Ko 移植版直接启用；纯 Cordis/Node 运行时插件会明确标注并拒绝伪安装。
- **应用语言**：跟随系统，或手动选择简体中文、繁體中文、English、日本語、한국어、Русский、العربية。

### 模型与工具

- 多服务商：OpenAI 兼容（Chat Completions / Responses）、Anthropic、Google，支持自定义 Base URL、Header、代理与多 Key 轮换；内置 OpenCode Go 订阅预设（`https://opencode.ai/zen/go/v1`）。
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
- **虚拟屏（Shizuku/Sui）**：在后台虚拟屏运行另一个 App，不占用主屏；AI 用 `virtual_screen_*` 工具通过实时画面 + 坐标操作，用户可在预览里直接触摸而不打断 AI。首页/通知/悬浮胶囊都可进入或停止；需 Shizuku 授权，部分 App 可能拒绝虚拟屏。
- **Agent 控制面**：任务运行时显示常驻通知与（授权后）顶部悬浮胶囊——点击展开"虚拟屏 / 打开 Air-Ko / 强制打断 AI"；敏感能力（虚拟屏、屏幕控制、麦克风、摄像头）会在通知/胶囊中明确提示。Agent 的操作主屏时会显示鼠标指针。
- **Agent 实验室**：设置 → Agent 实验室统一管理悬浮窗授权、主动助手、熄屏/后台运行、子智能体深度与并发、向量记忆、用量账本、字体语言与 DSH 兼容。
- **子智能体**：`subagent_spawn/result/cancel/list`，独立任务可并行/后台执行；顶栏和首页显示运行/后台数量；默认最多 1 层、8 个活跃（可调），子智能体不能绕过需用户审批的操作。
- **实时通话（实验）**：聊天页入口启动独立全屏语音/视频通话；连续流式 ASR → 当前模型 → TTS，视频时每句话附带最新摄像头画面。当前不是 Provider 原生 Realtime/WebRTC 全双工，真机效果需实测。
- **主动提问/提醒（实验，默认关）**：在 Agent 实验室开启并授予通知使用权（可选读取无障碍屏幕文字）；后台按间隔让 fast model 判断是否值得主动提醒，带冷却/每小时上限/静默时段；可追加到最近对话直接回复。
- **长任务**：取消内建步数/工具调用上限；断线 429/5xx（含流式）、混合审批工具批、system/注入裁剪、上下文被中断消息等问题已修复；流式生成每 2s 增量落库。进程被杀后不会自动续跑正在生成的一轮（无 DSH 式 durable run/resume）。
- **用量账本**：按 DSH 口径逐请求记录 Provider 原始用量（主循环每步/重试、标题、建议、压缩、记忆、主动、子智能体）；缺失计数不造 0，不做价格/账单合并；页面在 Agent 实验室。翻译/OCR 等个别后台调用尚未全部入账。
- **字体与自创语言**：上传 TTF/OTF/TTC 并写描述，AI 可通过 `font_library/font_use/font_reset` 理解并按需切换聊天字体；可维护自创语言/文字说明与示例，供 AI 解读。
- **向量记忆（实验）**：Agent 实验室开启后，用本地哈希特征向量按当前消息检索相关记忆片段附加到提示；非语义 embedding、不持久化索引。
- **DSH 插件兼容（实验）**：可把 DSH 风格 `SKILL.md` 或带 `prompt/instructions` 的 JSON 提示词包导入为 Air-Ko 提示词插件；不执行 Cordis Host JS、不加载 Client UI 插件（T2/T3 未实现，页面有分层说明）。
- **熄屏/后台设置**：可选择空闲时是否允许自动熄屏、运行中是否保持亮屏、熄屏/切后台后是否继续运行，以及是否额外持有 CPU 唤醒锁（更耗电）；关闭"后台继续"时熄屏会停止当前 Agent。

### 统计与数据

- 统计与花费：定点金额（1e-9）、缓存节省、覆盖率提示、自定义模型价格（最长通配匹配）。
- 备份 / 恢复，WebDAV 与 S3 同步；可选导出「终端信息」（发行版 + 桌面方案 + 工作区文件），导入后自动下载同款终端与桌面并显示恢复进度（旧备份里已移除的发行版 / 桌面回退为 Ubuntu / 不启用桌面）。

### Harness

- **可调 Harness**：单次工具输出上限、网络重试次数、上下文预算、子智能体深度/并发等。默认关闭；开启前会弹出警告，并需等待 5 秒才能确认。
- **步数/工具调用数已取消内建上限**（DSH 式）：循环由任务完成、用户停止、等待审批或上下文/并发阀门决定；旧 `maxSteps` 设置仅为兼容保留、不再生效。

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
