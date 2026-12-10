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

### 现状与目标

PC 另起进程跑 CLI，安卓没有这条路。目标：命令在**进程内**执行，不再起进程。分三步，前两步不碰电脑版行为。

**阶段 1：补设置项（不依赖 cli）**
- 手机端「码表方案」设置里加「切分输入」开关，对应 `engine.codetable.split_input`，走方案设置清单。这是 issue 作者真正要的开关，也是当初没同步的项。
- 同时核对「写进方案文件后，关直通关不掉」是否另有原因（现在推测是关闭同样依赖 `wind.cli`）。

**阶段 2：进程内的 CLI 后端（安卓先用）**
- 抽出一个 `CliBackend` 抽象：输入子命令参数，输出文本 + 退出码；两种实现：
  - 电脑端现有实现 = `rpc_online`（不变）；
  - 进程内实现 = 直接调主进程里 `wind-webdata` 的同一批 RPC 处理函数（`schema.getConfig` / `saveConfig` / `invalidate` 等，它们已经在 crate 里，不在 binary 里）。
- 安卓的 `ProcessRunner::run_self` 用进程内实现，先支持：`schema set|get|switch|list`、`config set|get`。认不出的子命令返回明确的错误 toast，不静默。
- 结果文本走现有的 `cli_toast_message`，保持与电脑端一致的提示。

**阶段 3（电脑端优化，需单独评审）**
- 把电脑端 `run_self` 也换成进程内实现：省去起进程、管道、读回 stdout 的线程。
- 风险：`apps/service` 的 CLI 是 binary crate，要把命令表挪进库 crate，还要保留 CLI 独立运行的路径（用户在终端敲命令仍走 `rpc_online`）；子进程隔离也会消失（命令卡住会占住动作线程，要有超时）。
- 阶段 2 做完、抽象稳定后再决定做不做，别和阶段 1、2 混在一次改动里。

### 测试

- 进程内后端：对 `schema set` 的键校验、类型转换、写入后引擎缓存失效各一条（对照 `schema_cli.rs::cmd_set`）。
- 本仓：用一条 `wind.cli("schema set … split_input true")` 的命令跑端到端，断言方案配置改变、候选行为变化。

## 实施顺序

1. A（逗号句号选候选）：用户最直接的诉求，改动面清晰。
2. B 阶段 1（切分输入设置项）：小。
3. B 阶段 2（进程内 CLI 后端，安卓用）。
4. B 阶段 3 单独评审后再定。
