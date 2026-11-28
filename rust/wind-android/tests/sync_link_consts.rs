//! 安卓同步页按原文整串比对核心的配置文本与忙碌回绝、授权回跳地址（SyncModel.kt 里的副本）。
//! Kotlin 单测不加载 native 库，取不到核心常量，所以由这里钉住副本：核心改字时这条会红。

use wind_mobile::sync::{
    APP_REDIRECT, BACKEND_UNKNOWN, CLEAR_BUSY, CLEAR_UNKNOWN, IMPORT_UNKNOWN,
    LINK_ERR_BAD_PASSPHRASE, LINK_ERR_BROKEN, LINK_ERR_NEED_PASSPHRASE, LINK_ERR_OTHER_ACCOUNT,
    LINK_ERR_TOO_NEW, LINK_IMPORT_ADOPT_FAILED, LINK_IMPORT_BUSY, LINK_NEED_LOGIN, RELOGIN,
};

const SYNC_MODEL: &str =
    include_str!("../../../app/src/main/java/com/windinput/ime/settings/SyncModel.kt");

/// 取 `const val NAME = "…"` 的字符串值
fn kotlin_const(name: &str) -> &'static str {
    let key = format!("const val {name} = \"");
    let start = SYNC_MODEL
        .find(&key)
        .unwrap_or_else(|| panic!("SyncModel.kt 里没有 {name}"))
        + key.len();
    let len = SYNC_MODEL[start..].find('"').expect("字符串没有结尾");
    &SYNC_MODEL[start..start + len]
}

#[test]
fn kotlin_copies_match_core_link_messages() {
    for (name, core) in [
        ("LINK_ERR_BROKEN", LINK_ERR_BROKEN),
        ("LINK_ERR_NEED_PASSPHRASE", LINK_ERR_NEED_PASSPHRASE),
        ("LINK_ERR_BAD_PASSPHRASE", LINK_ERR_BAD_PASSPHRASE),
        ("LINK_ERR_TOO_NEW", LINK_ERR_TOO_NEW),
        ("RELOGIN", RELOGIN),
        ("LINK_NEED_LOGIN", LINK_NEED_LOGIN),
        ("LINK_ERR_OTHER_ACCOUNT", LINK_ERR_OTHER_ACCOUNT),
        ("IMPORT_UNKNOWN", IMPORT_UNKNOWN),
        ("LINK_IMPORT_BUSY", LINK_IMPORT_BUSY),
        ("CLEAR_BUSY", CLEAR_BUSY),
        ("CLEAR_UNKNOWN", CLEAR_UNKNOWN),
        ("BACKEND_UNKNOWN", BACKEND_UNKNOWN),
        ("APP_REDIRECT", APP_REDIRECT),
        // 错误为「常量：原因」，Kotlin 按前缀比对
        ("LINK_IMPORT_ADOPT_FAILED", LINK_IMPORT_ADOPT_FAILED),
    ] {
        assert_eq!(
            kotlin_const(name),
            core,
            "SyncModel.kt 的 {name} 与核心不一致"
        );
    }
}
