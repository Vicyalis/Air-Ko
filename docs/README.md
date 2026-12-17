# Air-Ko 文档索引

| 文档 | 内容 |
| --- | --- |
| [../README.md](../README.md) | 项目介绍、核心功能、下载与安装、构建、已知限制 |
| [../CHANGELOG.md](../CHANGELOG.md) | 各版本更新日志（0.0.11 起双语；含 0.0.1–0.0.11） |
| [Air-Ko-v2-实施记录.md](Air-Ko-v2-实施记录.md) | 2026-12 两轮反馈（W0–W5 + 第二批 9 项）逐项实施、根因、代码位置、真机验证与限制；末尾含 0.0.11 发布与 ChatGPT 账号修复记录 |
| [benchmarks-0.0.10.md](benchmarks-0.0.10.md) | 0.0.10 性能基准与验证记录 |
| [references/chat-generation-pipeline.md](references/chat-generation-pipeline.md) | 聊天生成管线参考 |

## 当前版本

- **0.0.11**（2026-12-17，`versionCode 11`）：[GitHub Release](https://github.com/Vicyalis/Air-Ko/releases/tag/airko-0.0.11)
- 下载：`Air-Ko-0.0.11-arm64.apk`（推荐，~69 MB）/ `Air-Ko-0.0.11-universal.apk`（通用，~84 MB）
- 源码：`main` 分支 = tag `airko-0.0.11`；发布提交 `ec24b16`（此前 `072ee77` 为 ChatGPT 账号模式 SSE 修复）
- 平台：Android 8.0+（minSdk 26）；系统流体云 / 实时活动需 Android 16+ 且系统支持（ColorOS 16/17 已适配）

## 常用入口（应用内）

| 功能 | 入口 |
| --- | --- |
| 权限与全局审批（全部审查 / 跟随单项 / 全部放行）、Agent 熄屏后台 | 设置 → 权限与审查 |
| 虚拟屏（多屏、分辨率、并发数） | 聊天页右上角虚拟屏图标；设置 → 设备控制 → 虚拟屏与悬浮控制 |
| 插件 / 技能 / MCP 统一管理、商城、DSH 导入 | 设置 → 插件；右下角「商城」；右上「导入」/「DSH 兼容说明」 |
| `/` `@` 颜色与胶囊样式 | 设置 → 偏好设置 → 界面偏好 → 提及与调用样式 |
| Harness（Auto / 数字） | 设置 → Harness |
| 用量账本 | 聊天抽屉 → 统计（页底） |
| ChatGPT 账号登录 | 设置 → 模型与服务 → 提供商 → OpenAI → 配置 → 认证方式 → ChatGPT 账号 |
| 存储共享目录与用设备应用打开文件 | 设置 → 数据设置 → 存储管理 |
| 主动助手、流体云提示 | 设置 → 偏好设置 → 通知偏好 → 主动助手；设置 → 权限与审查 → 通知与提醒 → 实时活动 |

## 常见问题与限制（摘要）

- **OpenAI 账号模式为什么需要支持地区网络？** 登录走 `auth.openai.com`；不支持的地区会被 OpenAI 拒绝（`unsupported_country_region_territory`）。该模式是非官方 Codex 客户端接入，存在条款与风控风险；仅支持 Codex 文本 + 工具调用。
- **DSH 插件都能用吗？** 不是。只做导入 / 转换：`SKILL.md` 变技能、bundle 里的指令变提示词插件、`dsh-mcp-client` 的 streamable-http 行变 MCP；Cordis Host / Client JS、stdio MCP、`!!js` 不支持，会在导入报告与详情中明确标注。
- **虚拟屏打不开？** 需要 Shizuku 运行并授权；部分 App 拒绝虚拟屏。最多 4 屏；分辨率改动对新会话生效。
- **系统流体云不显示？** 需在系统设置打开本应用的「Show Live Updates on Live Alerts / 在实时活动上显示」；设置 → 权限与审查 → 实时活动 可查看状态并跳转。
- **重启后任务会继续吗？** 不会：进程被杀后不会自动续跑正在生成的一轮（无 DSH 式 durable run / resume）。

完整限制见 [README.md 的「已知限制」](../README.md#已知限制) 与 [实施记录](Air-Ko-v2-实施记录.md)。
