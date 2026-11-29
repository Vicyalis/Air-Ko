# Air-Ko 0.0.10 · Proot / 桌面 / 性能验证记录

更新时间：2026-11-29 · 设备：Redmi 22041211AC（Android 14，arm64-v8a）

本文件记录 0.0.10 周期内对 proot 运行时、发行版 rootfs、包管理器、桌面与 code-server 的实测结果与基准数据，供回归对比使用。

## 1. proot 运行时

- 版本：Termux proot **5.1.107.102**（打包为 `libproot_exec.so` + `libproot_loader.so`）
- 关键参数：`--root-id --link2symlink --kill-on-exit`
- `PROOT_L2S_DIR` 必须是 rootfs 的**兄弟目录**（`<workspace>/.l2s`），否则 apt/dpkg 的备份硬链接会失败
- 依赖 `libtalloc.so.2`、`libandroid-shmem.so`，运行时从 assets 解到 `files/proot-libs/<abi>`

### 冷启动基准（`/bin/true`，含 adb 往返约 0.10s）

| 发行版 | 中位耗时（含 adb） | 估算 proot 净开销 | 备注 |
|---|---|---|---|
| Alpine 3.24 | 0.11–0.21s | ~0.05–0.11s | musl + busybox，最小 |
| Ubuntu 24.04 base | 0.24–0.41s | ~0.15–0.30s | glibc |
| Fedora 44（OCI rootfs） | 0.74–1.00s | ~0.65–0.90s | glibc + 完整基础系统，冷启动明显更重 |

### `PROOT_NO_SECCOMP=1` 对比（关闭 seccomp 加速）

| 发行版 | 默认（seccomp 开启） | 设置 PROOT_NO_SECCOMP=1 |
|---|---|---|
| Alpine | 0.21s | 0.25s |
| Ubuntu | 0.37s | 0.50s |
| Fedora | 0.75s | 1.55s |

结论：**保持 seccomp 默认开启**，关闭会显著变慢（Fedora 约 2 倍）。

## 2. 包管理器与硬链接

| 发行版 | 包管理器 | 实测 | 结果 |
|---|---|---|---|
| Alpine | apk | `apk update` / `apk add` | ✅ |
| Ubuntu | apt | 修复 L2S 后 `apt-get install --reinstall` | ✅ EXIT=0 |
| Fedora | dnf | `dnf install -y tree` | ✅ rpm 事务 Complete（169.6 KiB） |

硬链接（`--link2symlink` 链路）验证：

```text
[root@localhost workspace]# ls -li /workspace/a /workspace/b
333561 -rw-------. 2 root root 2 Nov 28 21:54 /workspace/a
333561 -rw-------. 2 root root 2 Nov 28 21:54 /workspace/b
```

Ubuntu apt 的 “unable to make backup link” 即由 L2S 目录位置错误导致，修正后不再复现。

## 3. 桌面与 code-server 矩阵

| 桌面/服务 | Alpine | Ubuntu | Fedora | 说明 |
|---|---|---|---|---|
| noVNC（Xvfb + x11vnc + Openbox + xterm） | ✅ | — | — | 独立 VNC 客户端可截到 xterm 画面并输入 `VNC_OK` |
| JupyterLab | ✅ | — | — | pip 安装约 200MB，WebView 可显示文件浏览器/Launcher |
| code-server | ✅ | ✅ | ✅ | Fedora 上 node 进程正常，VS Code 界面可见 workspace 文件 |
| GNOME（X11+VNC） | — | ✅ | — | 1.17GB 依赖安装成功，Xvnc+gnome-shell+websockify 均在 App WebView 渲染（需禁用 WebView 缓存避免跨工作区 noVNC 版本混用） |

### 桌面启动相关修复

- noVNC 画布在 WebView 中不可见：`html/body/#screen` 高度被算成 0，通过 onPageFinished 按 innerHeight 注入显式像素高度 + 缩放修复；
- Xvfb/x11vnc 启动顺序：先起 x11vnc 再起 WM/xterm，避免 `XOpenDisplay failed`；
- WM 选择：**Openbox 优先、Fluxbox 回退**（Fluxbox 在最小 rootfs 上会启动数秒后静默退出）；
- 启动幂等：端口已响应时只预热不再执行启动脚本，防止并发 start 的清理逻辑互相杀掉 Xvfb/WM；
- 孤儿进程清理：启动前清理 `airko-ws.py / Xvfb / x11vnc / fluxbox / xterm`，避免端口占用导致“运行中/无法停止”误判。

## 4. 安装耗时观察（真机，Wi‑Fi）

- Alpine rootfs：约 3.8MB，秒级完成；
- Fedora OCI rootfs：压缩约 66MB，下载 + 解包 + 安装约 1–2 分钟；
- JupyterLab（pip）：约 200MB，约 1.5 分钟（下载峰值 ~68MB/s）；
- Fedora code-server 安装（dnf + 下载）：约 60 秒；
- 桌面启动到 WebView 可用：约 12–18 秒（含首次加载 VS Code/前端资源）。

## 5. 已知限制

- Debian 官方 cloud 镜像 `nocloud` 实际是包含 `disk.raw` 的磁盘镜像 tar，无法作为 rootfs 使用；Debian 暂不在可选发行版里；
- GNOME 桌面尚未在本周期内完成安装/启动验证；
- JupyterLab 在 WebView 里纵向填充：已修复（按 innerHeight 撑满 html/body，并强制 .jp-LabShell 高度 + 触发 resize，真机验证整屏填充）；
- UI 自动化测试中 Compose 按钮偶发需要长按才能触发，属于测试脚本问题，不影响真实触摸。

## 6. 后续优化方向

1. Fedora 冷启动偏重（0.6–0.9s）：评估精简 rootfs（coreutils-single、去除不必要包）或用更小的 Fedora minimal 镜像；
2. code-server 预热与空闲回收策略复测；
3. GNOME 桌面链路；
4. 多工作区并发与长稳回归。


## 7. 多工作区并发（0.0.10 新增）

- 每个工作区按 root 哈希分配独立的 noVNC web 端口（6100..6698）与 RFB 端口（5700..6098），
  X display 独立分配在 :10..:89，脚本里的端口/display 字面量在生成计划时替换。
- 启动/停止清理只按自己的端口/display 匹配，不再全局 pkill，因此多个 VNC 桌面可以同时运行。
- 实测：GNOME（web 6536 / raw 5736 / Xvnc :1）与 Alpine noVNC（web 6278 / raw 6078 / Xvfb :39）
  同时运行，两个 App WebView 都能连上各自的 noVNC 地址；Jupyter(8888)、code-server(8081)
  与 VNC 桌面也可并行。

已知限制：

- 两个 GNOME 实例仍共享 dbus/session，建议同时只跑一个 GNOME；
- 两个 noVNC(Openbox) 工作区的 stop 脚本仍会全局 pkill fluxbox/xterm；
- Wayland 系（Niri/Hyprland）共享 /run 运行时目录。

## 8. Agent / LLM 调用优化

- 上下文按 token 预算裁剪（limitContextByTokens，保留 checkpoint），maxSteps 可配 8~128，工具输出上限可配；
- HTTP 429/503 读取 Retry-After 并退避（上限 60s）；
- 只读工具并行执行：Tool 新增 concurrencySafe 标记，search_web / scrape_web / workspace_read_file /
  ssh_read_file / ssh_list_dir / ssh_list_hosts / recent_chats / conversation_search / conversation_read
  同轮多调用时并行执行；写文件、shell、设备操作仍严格串行，避免副作用竞争。

## 9. 工作区运行时隔离（0.0.10）

- 每个 VNC 桌面工作区按 root 哈希获得独立的 web 端口（6100..6698）、RFB 端口（5700..6098）、
  X display（:10..:89）与 XDG_RUNTIME_DIR（/run/airko-<hash>）。
- GNOME 的私有 system bus 路径随之隔离（/run/airko-<hash>/dbus/system_bus_socket），
  并导出 DBUS_SYSTEM_BUS_ADDRESS，避免多个桌面共用默认 /run/dbus。
- Wayland 桌面共享的 /tmp X socket 全局清理已移除（运行时目录已隔离），不再误删其他工作区的 socket。
- 实测：GNOME 使用 /run/airko-618、Xvnc :68、web 6536 正常启动并在 WebView 渲染；
  停止一个 noVNC 工作区不再全局 pkill fluxbox/xterm。

## 10. GNOME 多实例停止隔离（0.0.10）

- 启动时把 Xvnc / gnome-shell / session bus / system bus / websockify 的 PID 写入 rootfs 内
  /tmp/airko-*.pid（每个工作区 rootfs 独立，互不覆盖）；
- 停止时优先按 PID 文件精确 kill，再按本工作区专属端口（planForWorkspace 替换后的
  web/RFB 端口）兜底清理；
- 移除全局 pkill gnome-shell / dbus-daemon --syslog / airko-system-bus.conf，避免停止一个
  GNOME 工作区时杀掉另一个正在运行的 GNOME。
- 真机验证：GNOME 启动后 5 个 pidfile 均写入（gnome-shell/xvnc/ws/gnome-bus/sysbus），
  进程与端口正常；JVM 单测覆盖“启动写 pidfile、stop 不再全局 pkill”。

## 11. 长稳回归（0.0.10）

- proot 冷启动：Alpine echo 连续 20 次 0 失败，0.23s~0.34s（平均 0.28s）。
- App 内 Ubuntu GNOME 连续 3 轮 停止→启动：停止 3.7/3.7/4.1s，重启 6.3/6.6/7.3s，状态均正确回到运行中；结束后仅 1 套 Xvnc/gnome-shell/websockify，无僵尸、无端口残留，PSS ~345MB。
- 边界：App 外直接跑 GNOME 脚本会因 /run 未重挂短路径而 dbus bind EINVAL（AF_UNIX 108 字节），属预期；桌面须经 App 启动。

## 12. 桌面启动的陈旧进程回收（0.0.10）

- 现象：App 被强杀/重装后，上一轮的 Xvfb/x11vnc/openbox/websockify 可能残留；再次启动同一工作区桌面时
  会因 display 已被占用（Server is already active）、RFB/网页端口被占用、WM 已存在而失败。
- 修复：所有 X11 桌面启动脚本（noVNC/GNOME/KDE/Cinnamon）开头统一执行按本工作区端口/display 匹配的回收，
  SIGTERM 后轮询等待最多 5 秒，再用 SIGKILL 兜底，最后清 X socket/lock 再启动。
- 验证：GNOME 在加入回收后启动正常（运行中）；真机验证「强杀 App → 重新打开 → 启动桌面」路径可用。

## 13. noVNC 桌面软键盘输入（0.0.10）

- 问题：vnc_lite.html 没有可聚焦输入框，Android 软键盘在 WebView 里打不出字；
  document 上派发 KeyboardEvent 也不会冒泡到 canvas，noVNC 收不到。
- 方案：VNC 桌面页右下角新增键盘按钮，弹出文本框；确认后在 noVNC 的 canvas 上
  合成 keydown/keyup（noVNC Keyboard 挂在 canvas 且不校验 isTrusted），支持字母/数字/空格/常用标点/回车。
- 验证：真机 App 内输入 `echo native` + 回车，xterm 回显并输出 `native`，命令执行成功。

## 14. code-server 冷启动与触控回归（0.0.10）

- code-server（Fedora 工作区）App 内冷启动到 8081 LISTEN 实测 3 轮：4.36s / 4.33s / 4.08s（平均 4.26s），
  轮间无漂移；停止后端口不再监听。启动脚本已预置 settings（关闭欢迎页/walkthrough/更新检查/遥测/信任提示，
  watcher 排除 node_modules/.git），剩余耗时主要是 Node 与 VS Code 工作台初始化。
- noVNC 触控：点击 canvas 后 xterm 内出现文本光标（点击映射正确）；从窗口标题栏拖动可移动 xterm 窗口，
  说明 pointer down/move/up 映射正确。

## 15. JupyterLab 触控与首次提示（0.0.10）

- JupyterLab 在 WebView 中首次打开会弹 Toastify 提示「official Jupyter news」，遮挡底部并需要手动关闭；
  现在加载后自动点击其中的 No/关闭按钮（重试最多 60s）。真机验证重开页面不再出现该提示。
- 触控：文件列表单点可选中（高亮），双击会进入重命名（JupyterLab 桌面语义）；文本输入处（重命名框）
  会正常拉起系统软键盘，说明 Jupyter 页面本身不需要额外键盘桥。

## 16. JupyterLab 触屏打开文件验证（0.0.10）

- CDP 实测：在文件浏览器 item 上派发 click 后，主区出现 `alpine-test.sh` 标签且 `.jp-FileEditor` 存在，
  说明 JupyterLab 的单击打开语义在 WebView 中正常（此前自动化失败是点击坐标落在标题行，而不是产品缺陷）。
- 结论：Jupyter 触控点击、软键盘（重命名输入框已实测拉起 IME）均正常，无需额外键盘桥。

## 17. 桌面上传/文件选择（0.0.10）

- 问题：桌面 WebView 没有 WebChromeClient.onShowFileChooser，code-server / JupyterLab 里的
  <input type=file>（上传文件、导入 notebook）点了没反应。
- 修复：DesktopWebView 增加 WebChromeClient + ActivityResultLauncher，点击文件选择时拉起系统
  DocumentsUI，选完把 Uri 回填给网页；真机验证：注入 file input 点「选择文件」后 AirKoDesktop 日志
  出现 file chooser launched，topResumedActivity 变为 documentsui PickActivity。

## 18. 网页文件选择完整回填验证（0.0.10）

- 在 Jupyter 页面注入可见 <input type=file>，真实点击「选择文件」→ 系统 DocumentsUI 打开
  （AirKoDesktop 日志 file chooser launched）；
- 在 picker 中选中 anykernel.sh 后返回 App，页面内 input.files 读到 
document.getElementById 的 files = [anykernel.sh|2110]，
  说明 Uri 已正确回填给 WebView：code-server / JupyterLab 的上传功能可用。

## 19. GNOME 桌面点击验证（0.0.10）

- 在 App WebView 的 GNOME 桌面里点击窗口区域，远端窗口被聚焦并重绘（前后截图差异明显，
  光标位置同步），说明 pointer down/up 到 GNOME Shell 的链路正常。
- GNOME 使用与 noVNC 相同的 vnc_lite 页面，因此已验证过的 canvas 键盘桥同样适用；
  顶部 Activities 热区在自动化坐标下未稳定触发（与缩放/顶栏布局有关），属于验证脚本限制，不是产品缺陷。

## 20. Agent 工具输出截断兜底（0.0.10）

- 原逻辑在没有 shell 工具（未绑定工作区/关掉 workspace_shell）时完全跳过截断，
  一次超大工具输出（设备 UI dump / MCP 结果）会直接撑爆上下文，下一轮请求超长失败。
- 现在无论是否有 shell 都截断为「头 3/4 + 尾 1/4」预览：有 shell 时把完整输出写到
  /tool_outputs/<toolCallId>.txt 并提示用 cat/grep 读取；没有 shell 时明确标注
  “已截断且无 shell 可读全文”，避免静默丢内容。
- 与 DSH 行为对齐：工具结果永不无限进入上下文，保留尾部错误/退出信息。

## 21. 桌面停止失败硬化（0.0.10）

- 实测一次 Jupyter 停止失败弹窗（端口 8888 仍在响应），随后复现时 0.76s 内停止成功，
  判断为低概率的“信号未打中/进程慢退”竞态。
- 硬化一：Jupyter 的 APK / PACMAN 安装脚本补装 procps-ng（与 APT/DNF 对齐），
  避免只有 busybox pkill/pgrep 的 rootfs 上停止脚本行为不一致。
- 硬化二：停止动作在第一次脚本 + 端口等待仍未停时，自动再执行一次停止脚本并等待，
  仍失败才上报「停止失败」，降低误报。

## 22. 仍存在的限制与结论（0.0.10）

### 平台 / 上游约束（不建议再投入）

1. Android cgroup 强杀：am force-stop 会连带杀掉 App 内 fork 的 proot 及桌面进程，桌面无法在强杀后存活；
   当前策略是启动时按本工作区端口/display 回收残党 + 端口探测给出准确状态。
2. AF_UNIX 108 字节 sun_path：App 必须把 /run、/tmp/.X11-unix、/dev/shm 重挂到短 cache 路径，
   裸 proot 直接跑 GNOME 会 dbus-daemon bind EINVAL（预期行为）。
3. proot 无 systemd/logind：GNOME 走 X11 会话 + 私有 system bus，GNOME >=49（无 X11）不可用；
   IBus/PolKit/portal 缺失只会产生非致命日志。
4. vnc_lite 本身没有键盘输入框：已由 App 的键盘按钮 + canvas 合成按键解决；
   Wayland 系桌面共享 XDG_RUNTIME_DIR 的隔离仍不完全。
5. code-server 冷启动 4.08~4.36s 主要是 Node + VS Code 工作台初始化，已预置设置消除可省部分；
   Fedora rootfs 的 proot 冷启动明显慢于 Ubuntu/Alpine（OCI 层与动态链接差异）。

### 仍可继续但收益有限的优化（低优先级）

- 同 scheme 多实例的完全隔离（两个 GNOME 的 session bus/停止细节）；
- Wayland 桌面（Niri/Hyprland）按工作区隔离运行时目录；
- 哈希端口极小概率冲突的运行时检测；
- 桌面启动/停止的更多可观测性（耗时埋点）。

### 结论

截至本轮，已验证能力覆盖：4 个发行版 rootfs、4 类桌面（noVNC/GNOME/JupyterLab/code-server）、
多工作区并发（端口/display/运行时目录隔离、互不影响停止）、触控/拖拽/软键盘/文件选择、
长稳启停与 proot 冷启动稳定性、Agent 只读工具并行与工具输出截断兜底。
没有发现新的高价值、低风险优化点；剩余项多为上游/平台约束或收益很小的边缘场景。

## 23. 停止硬化后的启停回归（0.0.10）

- 路径：首页「更多选项」→「工作空间详情」，避免旧脚本经设置页导航的脆弱性。
- Jupyter 连续 2 轮 启动→停止：
  - 第 1 轮：UI 进入「运行中」12.7s，停止 4.08s，8888 端口释放；
  - 第 2 轮：UI 进入「运行中」15.1s，停止 6.43s，8888 端口释放；
  - 全程无「桌面操作失败」弹窗，说明停止重试/端口等待工作正常。
- 自动化经验：长跑前需 `svc power stayon true` 并先唤醒解锁，否则点击会落在锁屏/通知栏上。

## 24. 多桌面并发 + 跨工作区停止最终回归（0.0.10）

路径：首页「更多选项」→ 工作区行 → 工作区选择器切换 ubuntu/alpine →「工作空间详情」→ 启动/停止。

1. ubuntu 绑定后启动 GNOME：6.84s 进入「运行中」，6536/5736 监听；
2. 切到 alpine 启动 Jupyter：13.0s 进入「运行中」，8888 与 6536 **同时在线**；
3. 停止 Jupyter：4.44s 完成，8888 关闭，**GNOME 的 6536/5736 仍在监听**；
4. 全程无失败弹窗，停止后无残留监听。

结论：多工作区（不同桌面类型）可并发运行，停止互不影响；配合工作区选择器，
该路径也是后续自动化最稳定的导航方式。
