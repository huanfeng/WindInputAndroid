# 发版前加固的 e2e 用例（被 emu-test.sh source，依赖它的 check / check_match / section /
# tap_text / dump_xml / reset_pad / restart_pad / wait_chinese / write_kb_cfg /
# with_comment_off / ks_open / tap_ime / adb_ / adb_q 等）：
# 隐私政策页、分享诊断信息、恢复键盘设置、系统输入法列表只有一项。

# has_text / back_to_pad 定义在别的用例分组里，--only 只跑本文件时那些分组被滤掉、函数不存在，
# 这里用自己的一份（放在第一个 section 之前，快照总会保留）
rp_has_text() {   # 当前界面有没有这段文字（等界面稳定，最多约 4 秒）
    local try
    for ((try = 0; try < 6; try++)); do
        dump_xml | grep -q " text=\"$1\"" && { echo yes; return; }
        sleep 0.7
    done
    echo no
}
rp_back_to_pad() {   # 从设置回测试台（设置在前台时普通的 am start 拉不回来）
    adb_q shell am start -f 0x10008000 -n "$PKG/.settings.TestPadActivity"
    sleep 1
}
rp_settings() {   # 新开一个设置页并直达某一页（NEW_TASK | CLEAR_TASK，路由只在创建时读）
    adb_q shell am start -f 0x10008000 -n "$PKG/.settings.SettingsActivity" -e page "$1"
    sleep 2.5
}
rp_center() {   # 前台应用里文字为 $1 的节点中心 → "x y"
    local node
    node="$(dump_xml | sed 's/<node/\n<node/g' | grep -F " text=\"$1\"" | head -1)"
    [[ "$node" =~ bounds=\"\[([0-9]+),([0-9]+)\]\[([0-9]+),([0-9]+)\]\" ]] || return 1
    echo "$(( (BASH_REMATCH[1] + BASH_REMATCH[3]) / 2 )) $(( (BASH_REMATCH[2] + BASH_REMATCH[4]) / 2 ))"
}

section "[76] 关于：隐私政策页可打开，写明何时联网与系统提示的含义"
rp_settings about
tap_text 隐私政策
check "隐私政策页：何时联网" "yes" "$(rp_has_text '清风输入法只在三种情况下联网[^"]*')"
check "隐私政策页：启用时的系统提示" "yes" "$(row_y_of 启用时的系统提示 >/dev/null && echo yes || echo no)"
rp_back_to_pad

section "[77] 关于：诊断信息 → 诊断包弹出系统分享面板"
rp_settings about
tap_text 诊断信息
tap_text 诊断包
# 先在后台读日志、拼文本，再弹面板：慢的时候要好几秒，轮询而不是睡固定时长
rp_chooser() {
    # 先整段读进变量再匹配：脚本开着 pipefail，`dumpsys | grep -m1 | grep -q` 里 grep -m1 提前关管道，
    # 上游吃 SIGPIPE，整条管道就算失败——面板明明出来了也判 no
    local i focus
    for ((i = 0; i < 10; i++)); do
        focus="$(adb_ shell dumpsys window | grep mCurrentFocus | head -1)" || true
        [[ "$focus" =~ [Cc]hooser|intentresolver|[Rr]esolver ]] && { echo yes; return; }
        sleep 1
    done
    echo "$focus" >&2
    echo no
}
check "弹出了系统分享面板" "yes" "$(rp_chooser)"
adb_q shell input keyevent BACK
sleep 1
rp_back_to_pad

section "[78] 高级：恢复键盘设置清掉 ui.android.*（弹框确认），词库与输入设置不动"
# 基线配置 + 一项改过的键盘设置；恢复后 [ui.android] 里一项都不剩
write_kb_cfg "$(with_comment_off "$SUITE_KB_ORIG" | grep -vE '^[[:space:]]*haptic[[:space:]]*=' |
    awk '{ print } /^[[:space:]]*\[ui\.android\][[:space:]]*(#.*)?$/ { print "haptic = false" }')"
check "前置：写进了 haptic = false" "yes" \
    "$(adb_ shell cat "$KB_CFG" | grep -q '^haptic = false' && echo yes || echo no)"
core_before="$(read_core_cfg)"
rp_settings advanced
read -r rx ry <<< "$(rp_center 恢复键盘设置)" || true
if [[ -n "${ry:-}" ]]; then
    adb_q shell input tap "$rx" "$ry"; sleep 1
    tap_text 恢复; sleep 2   # 确认框
fi
kb_after="$(adb_ shell cat "$KB_CFG")"
check "恢复后 haptic / candidate_comment 都清掉了" "no no" \
    "$(grep -q '^haptic' <<< "$kb_after" && echo yes || echo no) $(grep -q '^candidate_comment' <<< "$kb_after" && echo yes || echo no)"
check "核心用户层（输入设置、方案）不动" "$core_before" "$(read_core_cfg)"
# 写回整套用例的基线配置
write_kb_cfg "$(with_comment_off "$SUITE_KB_ORIG")"
restart_pad
wait_chinese >/dev/null
reset_pad

section "[79] 系统输入法列表只有一项，切方案不增加"
rp_sub_count() {   # 系统里本输入法已启用的子类型数
    adb_ shell dumpsys input_method | awk -v id="$PKG/" '
        /^ *InputMethod #[0-9]+:/ { on = 0 }
        /mId=/ { on = index($0, "mId=" id) > 0 }
        on && /mSubtypeNameOverride=/ { n++ }
        END { print n + 0 }'
}
restart_pad
wait_chinese >/dev/null
reset_pad
check "只有 method.xml 那一项" "1" "$(rp_sub_count)"
ks_open
tap_ime 全键盘拼音
sleep 3
check "切到全拼后仍只有一项" "1" "$(rp_sub_count)"
reset_pad
tap_key n; tap_key i; sleep 0.8
tap_key SPACE; sleep 0.5
check "确实切到了全拼：ni 出「你」" "你" "$(get_pad_text)"
reset_pad
ks_open
tap_ime 五笔键盘
sleep 3
check_match "切回五笔：aa 出汉字" "$CN" "$(wait_chinese)"
reset_pad
