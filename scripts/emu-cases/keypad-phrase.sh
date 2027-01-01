# 九宫格打用户短语（被 emu-test.sh source，依赖它的 check / section / restart_pad / reset_pad /
# ime_bounds / tap_ime / get_pad_text / lang_menu_pick / set_core_active / EXT / PKG / WUBI_PIN 等）。
# 短语直接写进核心的用户短语文件再重启，跑完还原。核心侧同名用例见 wind-mobile 的 touch_tests.rs。

section "[102] 九宫格：编码 ge 的用户短语按 4 3 能出，且不占首选"
KP_FILE="$EXT/data/phrases.dict.yaml"
KP_ORIG="$(adb_ shell cat "$KP_FILE")"
[[ "$KP_ORIG" == *"..."* ]] || die "读不到用户短语文件 $KP_FILE"
kp_write() { printf '%s\n' "$1" | "$ADB" -s "$SERIAL" shell sh -c "'cat > $KP_FILE'"; }
adb_q shell am force-stop "$PKG"   # 停掉核心再改，免得退出时把旧内容写回来
kp_write "$KP_ORIG"$'\n'"ge"$'\t'"test@example.com"$'\t'"1000"
set_core_active 'active = "pinyin" # emu-test'
adb_q shell run-as "$PKG" rm -f shared_prefs/ime_state.xml
restart_pad; reset_pad; sleep 3
lang_menu_pick "全拼 · 九宫格"
sleep 6
tap_ime "4 GHI"; sleep 0.4; tap_ime "3 DEF"
sleep 0.6
check_match "4 3 的候选里有短语" '^[0-9]+ ' "$(ime_bounds test@example.com || echo 无)"
tap_ime test@example.com
sleep 0.6
check "点它上屏短语内容" "test@example.com" "$(get_pad_text)"
reset_pad
tap_ime "4 GHI"; sleep 0.4; tap_ime "3 DEF"; sleep 0.6
tap_candidate 0
check_match "首选仍是汉字" "$CN" "$(get_pad_text)"
reset_pad
adb_q shell am force-stop "$PKG"
kp_write "$KP_ORIG"
set_core_active "$WUBI_PIN"
adb_q shell run-as "$PKG" rm -f shared_prefs/ime_state.xml
restart_pad
