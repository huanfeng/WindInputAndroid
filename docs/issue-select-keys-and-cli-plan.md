# 逗号 / 句号选候选、`wind.cli` 安卓兼容：规划

> 来源：GitHub issue #3、#4（第 4 条）、#2。2026-12-09 调研结论与方案。

## 0. 前置事实（已读代码确认）

- 键位覆盖（`keymap.toml`）不支持改「点按」（`KeymapMerge.kt`：「阶段 1 不支持改点按」）。issue #4 把次选设在逗号键上无效，根因在此。
- 触屏键盘的行为由 `wind-mobile/src/touch.rs` 的 `press` 决定，与电脑端按键链路是**两层**：例如触屏数字键有候选时不选词（电脑端选）。电脑端 `keys.select_key_groups` / `session_actions` 是**有意**不管触屏的，这条不动。
- 现成的「手机端开关」通路：Kotlin 设置 → `RustSession.setAutoSpace` → `wind-android` 的 `set_auto_space` → `wind-mobile` 的 `TouchSession::set_auto_space`。新开关照搬。
- 电脑端的 `wind.cli` 是**另起进程**：`CoordProc::run_self` 用 `current_exe()` 再启动一次，子进程（`apps/service` 里的 `schema_cli.rs` 等）经 `rpc_online` 回连主进程，stdout 再被读回来变 toast。安卓上 `current_exe()` 是 `app_process`，所以必然不能用。

## A. 触屏逗号 / 句号选候选（#3、#4-4）

### 设计（已实现，2026-12-09）

新的**手机专用**逻辑，不读电脑端的 `keys.*`。核心收的不是「四种模式」，而是通用的**触屏按键绑定表**：

- 绑定文本：空白分隔的 `键=动作`，键是单个字符（未 Shift 的键面字符）。动作目前只有 `select:N`（有候选时选第 N 个，N 从 1 起）。例：`,=select:2 .=select:3`。认不出的项整项忽略，同键后写覆盖先写。动作类型 `#[non_exhaustive]`，新增动作（翻页、上屏首选……）不算破坏性改动。
- 设置项 `ui.android.touch_select_keys` 只是几档**预设**，在 Kotlin `TouchSelectKeys` 一处翻译成绑定文本：`off`（默认，空）/ `comma` / `period` / `comma_period`。以后键位自定义支持改「点按」，直接产出同样的绑定文本，核心不用动。
- 生效条件，全部满足才拦截，否则照原样当标点处理：触屏点按未 Shift 的字符键；正在组中文码（非英文组码、非快捷输入等文本缓冲模式）；候选数够到目标位次。
- 动作：`select_candidate_plain`（不补空格、不带标点），`consumed = true`。候选不够时不吞键，退回「首选上屏 + 标点」——这与电脑端 `keys.overflow.select_key = "ignore"` 不同，是有意的。
- 不处理：联想态、九宫格数字 / 左列符号（走 `press_literal`，不经 `press`）、长按气泡和上滑出的逗号句号、外接键盘。

### 改动面（实际）

| 层 | 文件 | 内容 |
|---|---|---|
| 主仓 | `wind-mobile/src/touch_bindings.rs` | 绑定表与解析（新） |
| 主仓 | `wind-mobile/src/touch.rs`、`lib.rs` | `set_touch_key_bindings`、`try_touch_binding`，在 `press` 数字分支之前 |
| 本仓 Rust | `rust/wind-android/src/lib.rs` | `set_touch_key_bindings(spec)`，uniffi 绑定已重新生成 |
| 本仓 Kotlin | `ImeSession` / `RustSession` / `DeferredSession` / `WindInputImeService` | 下发（照 `setTouchQuickTrigger`，核心未就绪时先记下） |
| 本仓 Kotlin | `keyboard/TouchSelectKeys.kt` | 预设 → 绑定文本 |
| 设置 | `settings_manifest.toml` | 键盘 → 键位 →「逗号句号选候选」 |

### 电脑端影响

只在 `touch.rs`，电脑端不构造 `TouchSession`，不受影响。仍按规矩跑 `wind-mobile` / `wind-coordinator` / `wind-engine` 完整测试。

### 测试

- `wind-mobile`：开关各档 × 候选够 / 不够 × 组码 / 非组码 / 英文，断言是否选词、是否吞键。
- 本仓 `key_flow.rs`：端到端打一个有多候选的编码，按 `,` 后上屏的是次选而不是首选加「，」。
- 单测不动的路径：开关 `off` 时行为与现在逐项一致。

### 待实现时核对

- 触屏逗号 / 句号键在布局里是 `Char` 还是被 Kotlin 先转成中文标点再传核心（读 `onKeyAction` 的 `KeyAction.Char` 分支，约 1262 行）。拦截点要在转换之前。
- 全角 / 中文标点开关下，判断用的是键面字符而不是输出字符。

## B. `wind.cli` 在安卓上可用（#2）

### 现状与结论

PC 另起进程跑 CLI，安卓没有这条路。**阶段 1、2 已实现**（2026-12-09），阶段 3 待评审。

**阶段 1（已做）：补设置项**——码表方案设置里新增「切分输入（实验性）」开关，对应
`engine.codetable.split_input`。核心 `schema_settings` 新增该项（只给纯码表），Kotlin 画成独立的一组。

**阶段 2（已做，与原计划有出入）：进程内执行**
- 协调器新增可注入的 `CliRunner`（`OnceLock`，电脑端留空，行为不变）；`CoordProc::run_self` 检测到注入就在本进程线程里跑，结果沿用 `cli_toast_message`。
- **没走原计划的「复用 wind-webdata 的 RPC 处理函数」**：`wind-webdata` 的依赖方向是它 → coordinator，且刻意不进手机的依赖闭包（会把 wind-transfer / fontdb 拉回来）。改为手机端自己实现子集（`wind-mobile/src/cli_inproc.rs`），落到 `MobileCore` 现成的方案设置接口。
- 已支持：`schema list|get|set|reset`。其余子命令（`config`、`ime`、`dict`、`backup`……）报「手机端暂不支持」并列出用法，不静默。
- 与电脑端的刻意差别：`schema set` 只认设置页列出的项并带值域校验，不能写任意键。
- 命令短语里的 `config.get/set/toggle`、`ime.*` 是命令栏自带函数，本来就在进程内，不经 `wind.cli`。

### 注意：配置里有个误导的示例

`config.toml` 工具栏注释里写了 `wind.cli("schema switch wubi86")`，但 CLI 里**没有 `schema switch`**（`schema` 只有 list / get / set / reset / rebuild / dict）。切方案该用命令栏的 `ime.*` 或设置，这行示例应改。

### 阶段 3（电脑端优化，需单独评审）

把电脑端 `run_self` 也换成进程内实现：省去起进程、管道、读回 stdout 的线程。
- CLI 各子命令在 `apps/service`（binary crate），都靠 `rpc_online` 回连主进程，输出直接 `println!`；要共用得先把命令表挪进库 crate，输出改走 writer，并保留终端里独立运行的路径。
- 子进程隔离会消失：命令卡住会占住动作线程，需要超时。
- 阶段 2 的手机实现与电脑端是两套，抽象稳定后再决定是否合并，别和别的改动混在一起。

### 测试

- 主仓 `cli_inproc_tests.rs`：`schema set` 写切分开关并读回、恢复；拒绝设置页没有的键和非法值；未知子命令报错并带用法；`schema list` 标出当前方案。
- 电脑端未改行为：协调器 `run_self` 只在注入了执行器时才走新分支。

## 实施顺序

1. A（逗号句号选候选）：已实现。
2. B 阶段 1（切分输入设置项）：已实现。
3. B 阶段 2（进程内 CLI，安卓用）：已实现。
4. B 阶段 3 单独评审后再定。
