# 邻键纠错：触点偏向相邻键时，候选里补上按相邻键读出的词（被 emu-test.sh source，依赖它的
# check / check_match / section / restart_pad / reset_pad / ime_xml / ime_bounds / tap_ime /
# get_pad_text / set_core_active / adb_q / PKG / WUBI_PIN 等）。
#
# 这组用例对落点的精度有要求（按在正中与按偏半个键是两种结果），不能用 key_center：它按默认
# 行高推算，只保证落在键内。这里从无障碍节点读每个键的真实边界。
# 核心侧同名用例见 wind-mobile 的 touch_tests.rs。

TP_XML=""
tp_scan() { TP_XML="$(ime_xml)"; }   # 键盘弹出后读一次键位；换层、重启键盘后要重读

tp_tap() {   # key [dx_permille] [self]：点在 key 的真实中心，横向偏 dx_permille/1000 个键距
    # 键距默认按 26 键（屏宽的十分之一）；第三个参数给 self 时按这个键自己的宽度（九宫格）
    local up="${1^^}" node l t r b pitch
    node="$(grep -oE 'text="'"$up"'"[^>]*bounds="\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]"' <<< "$TP_XML" | head -1)"
    [[ "$node" =~ bounds=\"\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]\" ]] \
        || die "键盘上找不到字母键 $up（tp_scan 读到的节点里没有）"
    l=${BASH_REMATCH[1]}; t=${BASH_REMATCH[2]}; r=${BASH_REMATCH[3]}; b=${BASH_REMATCH[4]}
    pitch=$(( GEO_W / 10 ))
    [[ "${3:-}" == self ]] && pitch=$(( r - l ))
    adb_q shell input tap $(( (l + r) / 2 + pitch * ${2:-0} / 1000 )) $(( (t + b) / 2 ))
    sleep 0.4
}
tp_type() { local i; for (( i = 0; i < ${#1}; i++ )); do tp_tap "${1:i:1}"; done; }

# 想打 hao、h 按到了 g 键靠 h 的那条边上：键盘仍判 g，编码是 gao，但候选里要有「好」。
# 按在 g 键正中则不出——打得准的键不被纠。
section "[101] 邻键纠错：h 按偏到 g 键边上，gao 的候选里有「好」；按正则没有"
set_core_active 'active = "pinyin" # emu-test'
adb_q shell run-as "$PKG" rm -f shared_prefs/ime_state.xml
restart_pad; reset_pad; sleep 3
tp_scan
tp_tap g 420; tp_type ao
sleep 0.6
check_match "g 偏右 + a + o：候选里有「好」" '^[0-9]+ ' "$(ime_bounds 好 || echo 无)"
check_match "「高」仍在候选里" '^[0-9]+ ' "$(ime_bounds 高 || echo 无)"
tap_ime 好
check "点「好」上屏的是「好」" "好" "$(get_pad_text)"
reset_pad
tp_type gao
sleep 0.6
check "g 按在正中：候选里没有「好」" "无" "$(ime_bounds 好 || echo 无)"
reset_pad
# 展开页左栏把两种读法分开列：全部 / gao / hao。点 gao 只剩没纠错的，点 hao 只剩纠出来的。
tp_tap g 420; tp_type ao
sleep 0.6
tap_ime 展开候选
sleep 1
check_match "展开页左栏有「全部」" '^[0-9]+ ' "$(ime_bounds 全部 || echo 无)"
check_match "展开页左栏有「hao」" '^[0-9]+ ' "$(ime_bounds hao || echo 无)"
# 编码栏里也有一个「gao」，按文字找会点到它：左栏的 gao 夹在「全部」与「hao」之间，按位置点
read -r al at ar ab <<< "$(ime_bounds 全部)"
read -r hl ht hr hb <<< "$(ime_bounds hao)"
adb_q shell input tap $(( (al + ar) / 2 )) $(( (ab + ht) / 2 ))
sleep 1
check "点 gao：候选里没有「好」" "无" "$(ime_bounds 好 || echo 无)"
check_match "点 gao：候选里有「高」" '^[0-9]+ ' "$(ime_bounds 高 || echo 无)"
tap_ime hao
sleep 1
check "点 hao：候选里没有「高」" "无" "$(ime_bounds 高 || echo 无)"
tap_ime 好
sleep 0.6
check "只看 hao 时点「好」上屏的是「好」" "好" "$(get_pad_text)"
reset_pad
set_core_active "$WUBI_PIN"
adb_q shell run-as "$PKG" rm -f shared_prefs/ime_state.xml
restart_pad

# 五笔：想打 wqvb（你好），w 按到 e 键靠 w 的那条边上成了空码 eqvb，候选里要有「你好」；
# 按在 e 键正中则仍是空码，选过纠错候选之后也一样（不把词记到打错的码上）。
section "[101b] 码表空码纠错：w 按偏到 e 键边上，eqvb 出「你好」；按正则仍是空码"
# 码表空码纠错默认关，这一组先打开，跑完写回
TP_CFG_ORIG="$(read_core_cfg)"
write_core_cfg "$(strip_section "$TP_CFG_ORIG" input.correction.proximity)"$'\n[input.correction.proximity]\ncodetable = true # emu-test\n'
restart_pad; reset_pad; sleep 2
tp_scan
tp_type eqvb
sleep 0.6
check "按在正中：eqvb 是空码" "无" "$(ime_bounds 你好 || echo 无)"
reset_pad
tp_tap e -420; tp_type qvb
sleep 0.6
check_match "e 偏左 + q + v + b：候选里有「你好」" '^[0-9]+ ' "$(ime_bounds 你好 || echo 无)"
tap_ime 你好
check "点「你好」上屏的是「你好」" "你好" "$(get_pad_text)"
reset_pad
tp_type eqvb
sleep 0.6
check "选过之后按在正中：仍是空码" "无" "$(ime_bounds 你好 || echo 无)"
reset_pad
write_core_cfg "$TP_CFG_ORIG"
restart_pad; reset_pad; sleep 2
tp_scan
tp_tap e -420; tp_type qvb
sleep 0.6
check "开关关着（默认）：按偏也不纠" "无" "$(ime_bounds 你好 || echo 无)"
reset_pad

# 双拼（小鹤）：想打 nihc（你好），h 按到 g 键靠 h 的那条边上成了 nigc，候选里要有「你好」；
# 按在 g 键正中则没有。
section "[101c] 双拼邻键纠错：h 按偏到 g 键边上，nigc 的候选里有「你好」；按正则没有"
set_core_active 'active = "shuangpin" # emu-test'
adb_q shell run-as "$PKG" rm -f shared_prefs/ime_state.xml
restart_pad; reset_pad; sleep 3
tp_scan
tp_type ni; tp_tap g 420; tp_tap c
sleep 0.6
check_match "n + i + g 偏右 + c：候选里有「你好」" '^[0-9]+ ' "$(ime_bounds 你好 || echo 无)"
tap_ime 你好
check "点「你好」上屏的是「你好」" "你好" "$(get_pad_text)"
reset_pad
tp_type nigc
sleep 0.6
check "g 按在正中：候选里没有「你好」" "无" "$(ime_bounds 你好 || echo 无)"
reset_pad
# 键对按反了先后：想打 womf（我们），wo 按成了 ow（拼不出音节），候选里要有「我们」
tp_type owmf
sleep 0.6
check_match "ow + mf（wo 按反了）：候选里有「我们」" '^[0-9]+ ' "$(ime_bounds 我们 || echo 无)"
reset_pad

# 九宫格：想打 426（好），4 按到了 5 键靠左的边上成了 526，候选里要有「好」；按在 5 键正中则没有。
# 开关默认关，这一组先打开，跑完写回。
section "[101d] 九宫格触点纠错：GHI 按偏到 JKL 键边上，526 的候选里有「好」；按正则没有"
set_core_active 'active = "pinyin" # emu-test'
TP_CFG_ORIG="$(read_core_cfg)"
write_core_cfg "$(strip_section "$TP_CFG_ORIG" input.correction.proximity)"$'\n[input.correction.proximity]\nkeypad = true # emu-test\n'
adb_q shell run-as "$PKG" rm -f shared_prefs/ime_state.xml
restart_pad; reset_pad; sleep 3
lang_menu_pick "全拼 · 九宫格"
sleep 6
tp_scan
tp_tap "5 jkl"; tp_tap "2 abc"; tp_tap "6 mno"
sleep 0.6
check "JKL 按在正中：候选里没有「好」" "无" "$(ime_bounds 好 || echo 无)"
reset_pad
tp_tap "5 jkl" -420 self; tp_tap "2 abc"; tp_tap "6 mno"
sleep 0.6
check_match "JKL 偏左 + ABC + MNO：候选里有「好」" '^[0-9]+ ' "$(ime_bounds 好 || echo 无)"
tap_ime 好
check "点「好」上屏的是「好」" "好" "$(get_pad_text)"
reset_pad
write_core_cfg "$TP_CFG_ORIG"
restart_pad; reset_pad; sleep 2
tp_scan
tp_tap "5 jkl" -420 self; tp_tap "2 abc"; tp_tap "6 mno"
sleep 0.6
check "开关关着（默认）：按偏也不纠" "无" "$(ime_bounds 好 || echo 无)"
reset_pad
set_core_active "$WUBI_PIN"
adb_q shell run-as "$PKG" rm -f shared_prefs/ime_state.xml
restart_pad
