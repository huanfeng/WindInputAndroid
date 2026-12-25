# 邻键纠错：触点偏向相邻键时，候选里补上按相邻键读出的词（被 emu-test.sh source，依赖它的
# check / check_match / section / die / restart_pad / reset_pad / tap_key / key_center / ime_bounds /
# tap_ime / get_pad_text / set_core_active / adb_q / PKG / GEO_W / WUBI_PIN 等）。
#
# 想打 hao、h 按到了 g 键靠 h 的那条边上：键盘仍判 g，编码是 gao，但候选里要有「好」。
# 按在 g 键正中则不出——打得准的键不被纠。核心侧同名用例见 wind-mobile 的 touch_tests.rs。

tp_tap() {   # key dx_permille：点在 key 上，触点相对键中心横移 dx_permille/1000 个键宽
    local kx ky
    read -r kx ky <<< "$(key_center "$1")"
    adb_q shell input tap $(( kx + GEO_W * $2 / 10000 )) "$ky"
    sleep 0.4
}

section "[98] 邻键纠错：h 按偏到 g 键边上，gao 的候选里有「好」；按正则没有"
set_core_active 'active = "pinyin" # emu-test'
adb_q shell run-as "$PKG" rm -f shared_prefs/ime_state.xml
restart_pad; reset_pad; sleep 3
tp_tap g 420; tap_key a; tap_key o
sleep 0.6
check_match "g 偏右 + a + o：候选里有「好」" '^[0-9]+ ' "$(ime_bounds 好 || echo 无)"
check_match "「高」仍在候选里" '^[0-9]+ ' "$(ime_bounds 高 || echo 无)"
tap_ime 好
check "点「好」上屏的是「好」" "好" "$(get_pad_text)"
reset_pad
tap_key g; tap_key a; tap_key o
sleep 0.6
check "g 按在正中：候选里没有「好」" "无" "$(ime_bounds 好 || echo 无)"
reset_pad
set_core_active "$WUBI_PIN"
adb_q shell run-as "$PKG" rm -f shared_prefs/ime_state.xml
restart_pad
