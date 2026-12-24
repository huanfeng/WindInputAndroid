//! 英文词频名次表在**安卓随包数据**（`app/src/main/assets/data`）上的端到端：核心找不到
//! `schemas/english/en_freq.txt` 时不报错，只是英文补全退回词库顺序，漏了没人看得出来。

use std::sync::Arc;

use wind_android::{CandidateUpdate, EngineCommand, InputStatus, UiEventListener, WindCore};

struct Silent;
impl UiEventListener for Silent {
    fn on_candidates(&self, _u: CandidateUpdate) {}
    fn on_hide_candidates(&self) {}
    fn on_status(&self, _s: InputStatus) {}
    fn on_notice(&self, _k: wind_android::NoticeKind, _t: String) {}
}

#[test]
fn bundled_english_completion_follows_frequency() {
    let data = std::path::PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("../../app/src/main/assets/data");
    let root = std::env::temp_dir().join(format!("wind-android-test-en-freq-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&root);
    let core = WindCore::new(
        data.to_string_lossy().into_owned(),
        root.join("u").to_string_lossy().into_owned(),
        root.join("l").to_string_lossy().into_owned(),
        "pinyin".into(),
        Arc::new(Silent),
    );
    core.focus_gained();
    let en = core
        .schemas()
        .iter()
        .position(|s| s.id == "english")
        .expect("英文方案应随包");
    core.run_command(EngineCommand::SelectSchema { index: en as u32 });
    std::thread::sleep(std::time::Duration::from_millis(200));
    for c in "PRODUC".chars() {
        core.key_down(c as u32, 0);
    }
    std::thread::sleep(std::time::Duration::from_millis(200));
    let items = core.candidates(0, 30).items;
    let at = |w: &str| {
        items
            .iter()
            .position(|t| t == w)
            .unwrap_or_else(|| panic!("候选里应有 {w}：{items:?}"))
    };
    assert!(at("product") < at("produce"), "常用词应在前：{items:?}");
    let _ = std::fs::remove_dir_all(root);
}
