//! 命令短语与方案词库在**安卓随包数据**（`app/src/main/assets/data`）上的检查：短语按组随包、
//! 覆盖安装后残留的旧单文件不起作用、可选词库的文件都在。

use std::sync::{Arc, Mutex};

use wind_android::{CandidateUpdate, InputStatus, UiEventListener, WindCore};

struct Silent;
impl UiEventListener for Silent {
    fn on_candidates(&self, _u: CandidateUpdate) {}
    fn on_hide_candidates(&self) {}
    fn on_status(&self, _s: InputStatus) {}
    fn on_notice(&self, _k: wind_android::NoticeKind, _t: String) {}
}

static LOCK: Mutex<()> = Mutex::new(());

fn assets() -> std::path::PathBuf {
    std::path::PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../../app/src/main/assets/data")
}

fn core(data: &std::path::Path, root: &std::path::Path) -> Arc<WindCore> {
    WindCore::new(
        data.to_string_lossy().into_owned(),
        root.join("u").to_string_lossy().into_owned(),
        root.join("l").to_string_lossy().into_owned(),
        "pinyin".into(),
        Arc::new(Silent),
    )
}

fn temp(tag: &str) -> std::path::PathBuf {
    let root = std::env::temp_dir().join(format!("wind-android-test-{tag}-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&root);
    std::fs::create_dir_all(&root).unwrap();
    root
}

#[test]
fn bundled_phrases_come_in_groups() {
    let _g = LOCK.lock().unwrap_or_else(|e| e.into_inner());
    let root = temp("phrase-groups");
    let core = core(&assets(), &root);
    let ids: Vec<_> = core.phrase_groups().into_iter().map(|g| g.id).collect();
    // 「手机常用」组只含 platform = 'mobile' 的条目，本测试跑在主机上看不到，只核对文件在
    assert!(assets().join("phrases/mobile.phrases.toml").is_file());
    for want in ["datetime", "symbols"] {
        assert!(ids.iter().any(|i| i == want), "缺短语组 {want}：{ids:?}");
    }
    let phrases = core.phrases();
    let date = phrases.iter().find(|p| p.code == "date").expect("日期短语应随包");
    assert_eq!(date.group, "datetime");
    assert!(phrases.iter().filter(|p| p.is_system).all(|p| ids.contains(&p.group)));
    core.phrase_group_set_enabled("datetime".into(), false).unwrap();
    assert!(!core.phrase_groups().iter().find(|g| g.id == "datetime").unwrap().enabled);
    let _ = std::fs::remove_dir_all(root);
}

/// 从旧版覆盖安装：`data/` 里还留着旧的单文件（安装器只覆盖、不删），不能多出一个「系统」组。
#[test]
fn leftover_single_phrase_file_is_ignored() {
    let _g = LOCK.lock().unwrap_or_else(|e| e.into_inner());
    let root = temp("phrase-leftover");
    let data = root.join("data");
    std::fs::create_dir_all(data.join("phrases")).unwrap();
    std::fs::copy(
        assets().join("phrases/symbols.phrases.toml"),
        data.join("phrases/symbols.phrases.toml"),
    )
    .unwrap();
    std::fs::write(
        data.join("system.phrases.toml"),
        "[[phrases]]\ncode = 'oldone'\ntext = '旧文件'\nweight = 1\n",
    )
    .unwrap();
    let core = core(&data, &root);
    assert_eq!(
        core.phrase_groups().into_iter().map(|g| g.id).collect::<Vec<_>>(),
        ["symbols"]
    );
    assert!(core.phrases().iter().all(|p| p.code != "oldone"));
    let _ = std::fs::remove_dir_all(root);
}

/// 随包方案声明的词库文件都在包里：少一个不会报错，只是那本词库开了没反应。
#[test]
fn declared_dictionaries_are_bundled() {
    let schemas = assets().join("schemas");
    for e in std::fs::read_dir(&schemas).unwrap().flatten() {
        let name = e.file_name().to_string_lossy().into_owned();
        if !name.ends_with(".schema.toml") {
            continue;
        }
        let text = std::fs::read_to_string(e.path()).unwrap();
        for l in text.lines().filter_map(|l| l.strip_prefix("path = \"")) {
            let p = l.trim_end_matches('"');
            assert!(schemas.join(p).is_file(), "{name} 声明的 {p} 没有随包");
        }
    }
}
