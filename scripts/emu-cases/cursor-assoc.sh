# 光标联想（被 emu-test.sh source，依赖它的 check / section / die / restart_pad / wait_chinese /
# reset_pad / tap_key / get_pad_text / adb_q / adb_ / PKG 等）。
#
# 改字时把光标挪到正文中间，按光标前的词出联想（mobile.association.cursor，默认开）：
# 光标在词边界出、在词中间不出；与光标后正文开头重复的候选滤掉；点联想插在光标处。
#
# 判据用五笔：trwu = 我们、wygd = 今天。

# 读候选条：按钮文字（去掉「，提示」尾巴）一行一个放进 CA_LIST，整份界面留在 CA_XML 供 ca_tap_first 取坐标。
# 按文档顺序候选在前、键盘键在后，读到 Q 键为止
ca_read() {
    adb_q shell uiautomator dump --windows /sdcard/a11y.xml
    CA_XML="$(adb_ shell cat /sdcard/a11y.xml)"
    CA_LIST="$(printf '%s' "$CA_XML" \
        | grep -oE 'class="android.widget.Button" package="'"$PKG"'" content-desc="[^"]*"' \
        | sed -E 's/.*content-desc="(.[^"，]*).*/\1/' \
        | awk '$0 == "Q" { exit } { print }')"
}
ca_tap_first() {   # 点上一次 ca_read 读到的第一个候选：联想 5 秒自动收起，再 dump 一次就可能来不及
    [[ "$CA_XML" =~ class=\"android.widget.Button\"\ package=\"$PKG\"\ content-desc=\"[^\"]*\"[^\>]*bounds=\"\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]\" ]] || return 1
    adb_q shell input tap $(( (BASH_REMATCH[1] + BASH_REMATCH[3]) / 2 )) $(( (BASH_REMATCH[2] + BASH_REMATCH[4]) / 2 ))
    sleep 0.8
}
ca_left() {   # 光标左移 n 格（方向键直接发给应用，IME 无编码时不拦）
    local i
    for (( i = 0; i < $1; i++ )); do adb_q shell input keyevent 21; done
    sleep 0.8
}
ca_type() {   # 五笔编码 + 空格上屏
    local k
    for k in $(echo "$1" | grep -o .); do tap_key "$k"; done
    tap_key SPACE
}

section "[98] 光标联想：挪到「我们|今天」出联想且不重复光标后的「今」；挪进词中间不出"
restart_pad
reset_pad
[[ -n "$(wait_chinese)" ]] || die "中文方案未就绪"
reset_pad   # 探针打的字留在框里
ca_type trwu; ca_type wygd
sleep 0.5
check "打出「我们今天」" "我们今天" "$(get_pad_text)"
ca_left 2
ca_read; c1="$CA_LIST"
echo "    光标在「我们|今天」：$(echo "$c1" | tr '\n' ' ')"
check "词边界出联想" "yes" "$([[ -n "$c1" ]] && echo yes || echo no)"
check "不出与光标后重复的「今」「今天」" "no" "$(echo "$c1" | grep -qxE '今|今天' && echo yes || echo no)"
ca_left 1
ca_read; c2="$CA_LIST"
echo "    光标在「我|们今天」：$(echo "$c2" | tr '\n' ' ')"
check "词中间不出联想" "" "$c2"

section "[99] 光标联想：点联想插在光标处，光标后正文不动"
adb_q shell input keyevent 22   # 右移回「我们|今天」
sleep 0.8
ca_read; pick="$(head -1 <<< "$CA_LIST")"
[[ -n "$pick" ]] || die "[99] 回到词边界没出联想"
ca_tap_first || die "[99] 读不到联想的位置"
sleep 0.5
check "插在光标处" "我们${pick}今天" "$(get_pad_text)"
reset_pad
