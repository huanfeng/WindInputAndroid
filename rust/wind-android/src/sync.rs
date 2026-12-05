//! 数据同步的 UniFFI 投影：[`wind_mobile::sync::MobileSync`] 的薄包装。
//!
//! 同步逻辑（加密、后端、冲突、设备名册）全在主仓；这里只把 JSON 字符串进出的门面暴露给 Kotlin。
//! 状态目录必须与构造 [`crate::WindCore`] 的 `local_root` 同一个：核心的本地目录
//! 就是桌面语义里的 `%LOCALAPPDATA%/WindInput`，同步的设置、状态与机密放其下 `sync/`。

use std::path::Path;
use std::sync::Arc;

use wind_mobile::sync::{ClipSink, DeviceHint, MobileSync, ShareResult as Res, ShareWhat as What};

use crate::WindCore;

/// 同步操作失败，`reason` 是门面给的原文（中文，可直接展示）。
#[derive(Debug, uniffi::Error)]
pub enum SyncError {
    Failed { reason: String },
}

impl std::fmt::Display for SyncError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            SyncError::Failed { reason } => f.write_str(reason),
        }
    }
}

impl std::error::Error for SyncError {}

fn failed(reason: String) -> SyncError {
    SyncError::Failed { reason }
}

/// 「发送到」页可选的在线设备；`key` 发送时原样传回。
#[derive(Debug, Clone, uniffi::Record)]
pub struct SharePeer {
    pub key: String,
    pub name: String,
    pub online: bool,
}

/// 「发送到」的内容；图片为 PNG / JPEG / WebP / GIF / BMP 原文件。
#[derive(Debug, Clone, uniffi::Enum)]
pub enum ShareContent {
    Text { text: String },
    Image { png: Vec<u8> },
}

/// 「发送到」的结果。
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum ShareResult {
    Ok,
    NoPeer,
    Offline,
    TooLarge { max_mb: u32 },
    TooLong { max_kb: u32 },
    Disabled,
    NotRunning,
    Empty,
    Failed,
}

impl From<Res> for ShareResult {
    fn from(r: Res) -> Self {
        match r {
            Res::Ok => Self::Ok,
            Res::NoPeer => Self::NoPeer,
            Res::Offline => Self::Offline,
            Res::TooLarge { max_mb } => Self::TooLarge { max_mb },
            Res::TooLong { max_kb } => Self::TooLong { max_kb },
            Res::Disabled => Self::Disabled,
            Res::NotRunning => Self::NotRunning,
            Res::Empty => Self::Empty,
            Res::Failed => Self::Failed,
        }
    }
}

/// 局域网剪贴板的宿主回调（同步线程调用，**非主线程**，Kotlin 侧自行 post）。
#[uniffi::export(with_foreign)]
pub trait ClipListener: Send + Sync {
    /// 收到一条同步来的剪贴板（已按 `id` 去重）。`notify` 为该不该提示（3 秒内连到的只第一条为真）；
    /// 提示不得带正文。
    fn on_clip_received(&self, id: String, from_name: String, text: String, notify: bool);
    /// 「自动写入系统剪贴板」开着时调用；返回是否写成。指纹已先登记，随后的复制回调不会把它发回去。
    fn write_clipboard(&self, text: String) -> bool;
    /// 收到一张图片的预告：只有缩略图（PNG，≤ 16 KiB，只放内存）。用户点选后再 `fetch_image`。
    fn on_image_offered(
        &self,
        id: String,
        from_name: String,
        size: u32,
        thumb_png: Vec<u8>,
        notify: bool,
    );
    /// 点选的图片取回来了（PNG）：插入当前输入框，不支持时写系统剪贴板；返回是否成功。同步线程上调用。
    fn write_image(&self, png: Vec<u8>) -> bool;
    /// 一句给用户的提示（图片只在局域网同步、超过上限、取图失败等），不含内容。
    fn on_notice(&self, text: String);
    /// 互传收妥。文件类已落在构造时给的接收目录里的 `path`（应用私有），由宿主转存到下载目录并提示；
    /// `to_clipboard` 为短文本，已经 `write_clipboard` 写进剪贴板，`path` 为空。
    /// `kind`：0 文件、1 图片、2 文本。不含内容。
    #[allow(clippy::too_many_arguments)]
    fn on_transfer_done(
        &self,
        id: String,
        from_name: String,
        name: String,
        size: u64,
        kind: u8,
        path: String,
        to_clipboard: bool,
    );
    /// 互传没收成；`reason` 可直接展示。
    fn on_transfer_failed(&self, from_name: String, reason: String);
}

/// 把 [`ClipListener`]（UniFFI 外部实现）接到门面的 [`ClipSink`] 上，理由同 `ListenerSink`。
struct ListenerClipSink(Arc<dyn ClipListener>);

impl ClipSink for ListenerClipSink {
    fn received(&self, id: &str, from_name: &str, text: &str, notify: bool) {
        self.0
            .on_clip_received(id.into(), from_name.into(), text.into(), notify);
    }

    fn write_clipboard(&self, text: &str) -> Result<(), String> {
        if self.0.write_clipboard(text.into()) {
            Ok(())
        } else {
            Err("系统剪贴板写入失败".into())
        }
    }

    fn received_image(&self, id: &str, from_name: &str, size: u32, thumb_png: &[u8], notify: bool) {
        self.0.on_image_offered(
            id.into(),
            from_name.into(),
            size,
            thumb_png.to_vec(),
            notify,
        );
    }

    fn write_image(&self, png: &[u8]) -> Result<(), String> {
        if self.0.write_image(png.to_vec()) {
            Ok(())
        } else {
            Err("图片没能插入或写进剪贴板".into())
        }
    }

    fn notice(&self, text: &str) {
        self.0.on_notice(text.into());
    }

    fn transfer_done(
        &self,
        id: &str,
        from_name: &str,
        name: &str,
        size: u64,
        kind: u8,
        path: &str,
        to_clipboard: bool,
    ) {
        self.0.on_transfer_done(
            id.into(),
            from_name.into(),
            name.into(),
            size,
            kind,
            path.into(),
            to_clipboard,
        );
    }

    fn transfer_failed(&self, from_name: &str, reason: &str) {
        self.0.on_transfer_failed(from_name.into(), reason.into());
    }
}

/// 数据同步句柄，与 [`WindCore`] 同生命周期。
#[derive(uniffi::Object)]
pub struct MobileSyncHandle {
    inner: Arc<MobileSync>,
}

#[uniffi::export]
impl MobileSyncHandle {
    /// - `user_dir`：用户目录（与构造核心的 `user_root` 同一个）
    /// - `state_dir`：本地状态目录（与构造核心的 `local_root` 同一个）
    /// - `device_name`：系统里的设备名（取不到传空串）；`device_model`：厂商与型号。
    ///   设置里没填名称时作默认显示名，并派生新设备的设备号
    /// - `receive_dir`：互传文件先落的目录（应用私有，如 `filesDir/transfer`）
    #[uniffi::constructor]
    pub fn new(
        core: Arc<WindCore>,
        user_dir: String,
        state_dir: String,
        device_name: String,
        device_model: String,
        receive_dir: String,
    ) -> Arc<Self> {
        Arc::new(Self {
            inner: MobileSync::new(
                Path::new(&user_dir),
                Path::new(&state_dir),
                core.core.clone(),
                DeviceHint {
                    name: device_name,
                    model: device_model,
                },
                Path::new(&receive_dir),
            ),
        })
    }

    /// `{settings, installed, has_secret}`（JSON，不含机密）
    pub fn get_settings(&self) -> String {
        self.inner.get_settings()
    }

    /// 入参为同步设置 JSON；校验失败返回原因，不落盘
    pub fn set_settings(&self, json: String) -> Result<String, SyncError> {
        self.inner.set_settings(&json).map_err(failed)
    }

    /// 同步状态 JSON：`{enabled, phase, last_ok, last_error, pending, conflicts, …}`
    pub fn status(&self) -> String {
        self.inner.status()
    }

    /// 执行同步命令，阻塞至有回执（最多 60 秒），**必须在后台线程调用**。
    /// 回执可能含密钥（`export_key`），不要记日志。
    pub fn command(&self, op: String, args_json: String) -> Result<String, SyncError> {
        self.inner.command(&op, &args_json).map_err(failed)
    }

    /// 到期则后台起一轮同步并立即返回 true（键盘弹出时调用，耗时可忽略）
    pub fn sync_if_due(&self, min_interval_secs: u64) -> bool {
        self.inner.sync_if_due(min_interval_secs)
    }

    /// 接上剪贴板收件与写入（进程内一次）
    pub fn set_clip_listener(&self, listener: Arc<dyn ClipListener>) {
        self.inner
            .set_clip_sink(Arc::new(ListenerClipSink(listener)));
    }

    /// 键盘显示：开着「同步剪贴板」时起局域网监听与发现（立即返回，不阻塞主线程）
    pub fn clip_start(&self) {
        self.inner.clip_start();
    }

    /// 键盘收起：停掉局域网监听与公告（立即返回）
    pub fn clip_stop(&self) {
        self.inner.clip_stop();
    }

    /// 「发送到」页打开：键盘没显示也拉起局域网引擎（可叠加，立即返回）
    pub fn clip_share_session_start(&self) {
        self.inner.clip_share_session_start();
    }

    /// 「发送到」页关闭：键盘仍显示时引擎继续运行（立即返回）
    pub fn clip_share_session_end(&self) {
        self.inner.clip_share_session_end();
    }

    /// 当前在线的同圈设备（毫秒级，不等网络）；引擎没在运行为空
    pub fn clip_share_peers(&self) -> Vec<SharePeer> {
        self.inner
            .clip_share_peers()
            .into_iter()
            .map(|p| SharePeer {
                key: p.key,
                name: p.name,
                online: p.online,
            })
            .collect()
    }

    /// 「发送到」已发出、对方还没取完的份数，分享会话据此决定何时收尾。引擎没在运行为 0；
    /// 同步线程忙（慢网络的命令占着）答不上来为 null，当作仍有在途。最多阻塞约 2 秒，**须在后台线程调用**
    pub fn clip_share_pending(&self) -> Option<u32> {
        self.inner.clip_share_pending()
    }

    /// 把文字或图片只发给 `key` 指的设备并等回执（最多约 8.5 秒，**须在后台线程调用**）
    pub fn clip_send_to(&self, key: String, what: ShareContent) -> ShareResult {
        let what = match what {
            ShareContent::Text { text } => What::Text(text),
            ShareContent::Image { png } => What::Image(png),
        };
        self.inner.clip_send_to(&key, what).into()
    }

    /// 本机复制了这段文本；`excluded` = 来源标了敏感（密码管理器），不发送。立即返回
    pub fn on_local_copy(&self, text: String, excluded: bool) {
        self.inner.on_local_copy(&text, excluded);
    }

    /// 本机复制了图片（PNG，≤ 10 MB）。开了「同步图片」且引擎在运行时向局域网同圈设备发预告。立即返回
    pub fn on_local_image_copy(&self, png: Vec<u8>) {
        self.inner.on_local_image_copy(png);
    }

    /// 用户点选了同步来的图片：向来源设备取原图，成功后经 `ClipListener.write_image` 交回。
    /// 阻塞至取完（最多 60 秒），**必须在后台线程调用**
    pub fn fetch_image(&self, id: String) -> Result<(), SyncError> {
        self.inner.fetch_image(&id).map_err(failed)
    }

    /// 宿主把这段文本写进系统剪贴板**之前**调用：随后的复制回调不发出
    pub fn written_by_us(&self, text: String) {
        self.inner.written_by_us(&text);
    }

    /// 停止同步线程，幂等
    pub fn shutdown(&self) {
        self.inner.shutdown();
    }
}
