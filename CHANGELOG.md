# 更新日志 / Changelog

Air-Ko 的版本记录。最新版本见 [Releases](https://github.com/Vicyalis/Air-Ko/releases)。

## 0.0.11 — 2026-12-17

> 这是一次把 Air-Ko 从「带 Agent 能力的聊天客户端」推进到「本地 AI Agent 工作台」的大版本：新增虚拟屏多屏与手势、权限与审查中心、插件 / 技能 / MCP 统一页与商城、Harness 统一 Auto 控件、`/ @` 彩色调用 UI、ChatGPT 账号模式；并修复了共享目录与 AI 沙盒不一致、ChatGPT 账号登录后无法聊天等问题。
>
> 发布包：`Air-Ko-0.0.11-arm64.apk`（~69 MB）、`Air-Ko-0.0.11-universal.apk`（~84 MB）；`versionCode 11`，包名 `com.airko.app.debug`。逐项根因、真机验证与限制见 [docs/Air-Ko-v2-实施记录.md](docs/Air-Ko-v2-实施记录.md)。

更新内容:

- 新增「虚拟屏」：可在后台同时运行最多 4 个应用并随时切换；手指可直接点按、拖动，也能让 AI 看画面代为操作；分辨率与并发数可在设置里调整。
- 新增「权限与审查」：集中查看并跳转全部权限；一键切换「全部审查 / 跟随单项 / 全部放行」；精简了大量冗长说明。
- Harness 改版：步数、上下文预算、工具输出上限、重试次数、子智能体深度与并发统一为「Auto 或直接填数字」，去掉滑块；加入子智能体与向量记忆。
- 插件、技能、MCP 统一到一页管理（开关、点名称看详情）；右下角商城可下载社区插件/技能；支持导入 DSH 插件包；可在聊天中让 AI 创建技能、插件或 MCP。
- `/` `@` 输入升级：选中的调用项在输入框内着色并在底部以圆角胶囊显示，可单独移除；可在 设置 → 界面偏好 选择 DSH / Codex 预设或自定义颜色。
- 用量账本并入统计页；逐请求用量与费用估算更完整。
- OpenAI 支持用 ChatGPT 账号登录并消耗订阅额度聊天；修复登录后无法聊天的问题；移除提供商里的推荐列表。
- 修复共享目录与 AI 沙盒不一致（AI 能看到并打开共享文件）；存储管理中的文件可直接用平板上已安装的应用打开。
- 主动助手提醒会新建独立对话并从通知直达，使用助手自己的名字与头像；新增实验性语音/视频通话、字体与自创语言；任务进度接入系统流体云，可从卡片快捷打断。
- 修复长对话打开崩溃、断流不重试、工具审批中断、回车误发送等问题；工作区精简为 Ubuntu / Debian + code-server，旧数据自动兼容。

Updates:

- New Virtual Screens: run up to 4 apps in the background and switch freely; operate them by touch or let AI act from the live view; adjust resolution and concurrency in Settings.
- New Permissions & Review hub: see and jump to every permission in one place; switch all tool approvals between Review All / Follow Each / Allow All with one tap; much shorter descriptions.
- Reworked Harness: step limit, context budget, tool output limit, retries, subagent depth and concurrency now share one "Auto or number" control (sliders removed); added subagents and vector memory.
- Plugins, Skills and MCP are managed on one page with switches and detail views; the bottom-right Store installs community plugins/skills; DSH plugin bundles can be imported; ask AI in chat to create a Skill, plugin or MCP.
- Upgraded `/` and `@` input: selected items are highlighted in the input and shown as rounded chips below, removable one by one; choose DSH / Codex presets or a custom color in Interface preferences.
- The usage ledger is now part of Stats, with fuller per-request usage and cost estimates.
- OpenAI ChatGPT account sign-in lets you chat on your subscription; fixed chatting after login; removed recommended providers.
- Fixed shared workspace folders not matching the AI sandbox (AI can now see and open shared files); files in Storage can be opened with apps installed on the tablet.
- Proactive reminders now start their own chat and open directly from the notification with the assistant's own name and avatar; experimental voice/video calls, custom fonts and languages; task progress appears in system Live Alerts with quick-stop.
- Fixed crashes opening long chats, no retry after dropped streams, interrupted tool approvals and accidental sends; workspace simplified to Ubuntu / Debian + code-server with automatic migration of old data.

### 0.0.11 修复 / Fixes

- **ChatGPT 账号登录后无法聊天**（`Invalid content-type: null`）：Codex 账号后端返回 `200 OK` + SSE 正文但没有 `Content-Type` 响应头，okhttp-sse 直接拒绝。为 `SSEEventSource` 增加显式 `allowMissingContentType` 开关（默认仍严格校验），仅 Codex 账号请求启用；新增 4 个单测。真机用已登录的 ChatGPT Plus 账号验证：文本回复与工具调用（`get_time_info`）均正常。
- **TTS 悬浮窗销毁竞态**：`FloatingWindow` 在 Activity 销毁后调用已取消的控件导致 `FxControl 已被 cancel` 崩溃并进入 SafeMode；已对 `show / hide / cancel` 做保护。

### 0.0.11 已知限制

- OpenAI 账号模式走 Codex 客户端非官方接入（公开 client_id + `chatgpt.com` 后端），可能违反 OpenAI 条款并存在账号风控 / 下线风险；需要支持地区的网络环境；只支持 Codex 文本对话与工具调用，不支持 Embedding / 图片 / 余额查询；token 自动刷新 / 401 重试 / 429 限速 / 退出撤销未完整真机验证。
- DSH 兼容只做导入 / 转换：不执行 Cordis Host / Client JS，不支持 stdio MCP 与 `!!js`；`commands/*.md` 只作提示词片段；商城是社区目录，索引内容可能变化。
- 虚拟屏需 Shizuku 授权，部分 App 可能拒绝虚拟屏；上限 4 屏；当前按竖屏比例缩放；拖动 / 长按 / 多指未逐项真机验证。
- ColorOS 会强制应用小图标并按应用聚合；系统流体云需在系统设置开启实时活动。
- 存储管理的文件夹「用其他应用打开」在系统 Files 只到首页（文件打开已实测成功）。
- 主动提醒 / 实时通话 / 向量记忆为实验功能；进程被杀后不会自动续跑正在生成的一轮。

---

## 0.0.10 — 2026-12-01

Air-Ko 0.0.10：Linux 工作区与桌面可靠性、长对话崩溃修复。

- 修复 proot 下 dpkg 硬链接失败（perl-base 等），大型 apt 安装可正常完成；新增 Debian 12 rootfs（LXC 静态镜像，约 95 MB）。
- 多工作区桌面并发：按工作区分配独立 noVNC/RFB 端口、X display 与运行时目录，停止互不影响；陈旧进程自动回收、PID 精确停止、清理按工作区隔离。
- JupyterLab 整屏填充、首次通知自动关闭、触控与软键盘可用；noVNC 显示、软键盘输入、点击/拖动触控、网页文件选择（上传）修复；proot 冷启动约 0.2–0.3s。
- 修复长对话 / 多段文本消息打开时崩溃（`A SelectionState can only be bound to one SelectionContainer`），按消息内容块独立创建 `SelectionState`；打开全部既有对话验证通过。
- 合并此前远程分支的 SSH 远程主机、release 变体与 baseline profile 等工作。

## 0.0.9 — 2026-11-28

Air-Ko 0.0.9：真机调试修复 + 启动优化。

- 修复每条消息可能报 `fromIndex(0) > toIndex(-1)`：流式增量视觉转换误用 `lastIndex`，改为先保存 `splitIndex`。
- SSH 远程主机「信任并保存」补上主机指纹；测试连接失败 / 超时会显示原因。
- 「选中文字 → 引用并追问」迁移到 Compose 1.13 的 `TextContextMenu`。
- 分发版改用 release 变体（保留 `.debug` 包名 + debug 签名，带 baseline profile）：冷启动 2.80s → 0.34–0.36s；arm64 APK 89.1 MB → 71.9 MB，universal 105.4 MB → 87.0 MB。

## 0.0.8 — 2026-11-28

Air-Ko 0.0.8：远程主机（SSH）。

- 设置 › 远程主机（SSH）：添加 / 编辑 / 删除主机，支持密码或 PEM 私钥登录、默认工作目录；密码与私钥保存在 Android Keystore 加密存储。
- 首次连接 TOFU：测试连接显示 SSH 主机指纹，用户核对后「信任并保存」；未信任主机不静默接受新指纹。
- AI 工具：`ssh_list_hosts`、`ssh_exec`、`ssh_read_file`、`ssh_write_file`、`ssh_list_dir`（命令 / 写入默认需批准）。
- SSH 端口转发：远端 127.0.0.1 模型服务（Ollama / vLLM 等）可通过本地端口映射到 `http://127.0.0.1:<本地端口>/v1`。

## 0.0.7 — 2026-11-28

Air-Ko 0.0.7：Agent 调用、`/ @` 补全与 Shizuku 稳定性。

- 终端顶栏新增「打开工作区桌面」「下拉聊天」；消息选中文本菜单新增「引用并追问」；侧边栏临时对话入口改为整行。
- `/` `@` 补全按来源轮转合并，各类都有露出；Esc 关闭；选中项自动滚入可视区；裸 `/` `@` 回车仍发送；`@` 工作区文件插入绝对路径 `/workspace/...`。
- 供应商 429 / 5xx（含 408/409/425/529）自动重试（指数退避 + 抖动，已出 token 的流不重放）；工具失败文本只保留异常类型 / 消息 / 前三帧；工具输出截断保留头 + 尾。
- Shizuku：UserService 输出封顶 64 KB；掉线后监听 binder death 重新绑定；exec 客户端超时；截图落盘后分块拉回；`settings put` 的 POSIX 单引号转义；`device_install` 流式推送。

## 0.0.6 — 2026-11-28

Air-Ko 0.0.6：诊断 / 容错更新。

- 错误卡片显示异常类型与堆栈最上两帧，可一键复制完整堆栈；错误卡片停留 5s → 15s。
- 单个输入 / 输出 transformer 抛异常只跳过该 transformer；会话落库 / FTS 索引失败不再让已生成的回复变成错误卡片。

## 0.0.5 — 2026-11-27

Air-Ko 0.0.5：聊天性能、proot / 桌面启动速度与稳定性，以及「引用并追问」。

- 新增「引用并追问」：消息操作面板与「选择并复制」面板可把内容作为 Markdown 引用填入输入框，支持按选区引用。
- 聊天性能：流式 chunk 合并 + 只更新最后一条消息；消息节点增量落库、FTS 增量索引；视觉转换只重算最后一条；保存会话重计算移出主线程。
- proot / Linux / 桌面：超时 SIGQUIT → 宽限 → SIGKILL 清理整棵 guest 进程树；启动时回收遗留 proot 进程与 `.l2s`；终端前台服务持有 wakelock；code-server 宿主侧探测安装、条件等待启动；rootfs 事务化安装、磁盘预检、权限位还原、解压加速。
- 修复 Step TTS 未注册进 Types 的问题。

## 0.0.4 — 2026-11-24

Air-Ko 0.0.4：工作区目录绑定、OpenCode Go 预设与设备控制通知。

- 新增 OpenCode Go 提供商预设（`https://opencode.ai/zen/go/v1`），预置 DeepSeek、Kimi、GLM、MiniMax、MiMo 等模型。
- 工作区文件区可绑定 Android 真实目录（绑定挂载 / 符号链接、旧文件迁移、使用目录与使用方式）；存储管理改为选择工作区文件 / 文件夹后选择目标目录导出。
- 工作区工具默认免审批；新增「允许全部命令」（包含工作区工具与设备控制）；设备控制运行时显示「设备正在被 Air-Ko 控制」通知，可强制暂停。
- 修复启动直达桌面 / 终端后退出无法回主页、临时对话仍出现在侧边栏、无用户终端标签时不会自动打开终端等问题；桌面悬浮聊天支持附件且默认不固定；启动图标改为白底黑字 Air 字标。

## 0.0.3 — 2026-11-24

Air-Ko 0.0.3：插件与 DSH 市场。

- 插件页接入 dshopen.org 与 DSH 插件目录（dsh-plugin-catalog）：搜索、来源 / 分类筛选、详情、下载安装、Android 兼容级别标注。
- 安装按包内容自动选择：已移植插件直接安装内置提示词移植版；含 `SKILL.md` 的包装为技能；只含指令文件的装为提示词插件；纯 Cordis / Node 运行时插件明确提示需要 DSH 宿主，不伪造安装成功。
- 下载 npm tarball 校验 shasum；支持 GitHub commit 归档；解压限制文件数 / 单文件 / 总量并拒绝路径穿越；技能、MCP、插件商店按类型隔离加载。
- 修复启动工作区与 Harness 调参未持久化；加固终端恢复、备份、工作区桌面与插件文件路径校验。

## 0.0.1 — 2026-11-22

Air-Ko 首个版本：基于 RikkaHub、TinyContainer、Reticle 的 Android LLM 客户端衍生版。

- 全新优化的 Linux 工作区（多种发行版与桌面、code-server 便携编辑器）；通过无障碍 + Shizuku 的手机控制；统计与花费（定点金额、缓存节省、覆盖率提示、自定义模型价格）；arm64 / universal 双包。

---

更早的发布记录见 [GitHub Releases](https://github.com/Vicyalis/Air-Ko/releases)。
