package com.windinput.ime.settings

import com.windinput.ime.settings.SyncModel.KeyState
import org.json.JSONObject

/**
 * 「同步密钥」区块的纯逻辑：同一把密钥既是数据同步的加密密钥，也决定设备互联的圈子（核心设计 `sync-clipboard.md` §3.7）。
 * 格式与弱密钥的权威校验在核心，这里只做本地即时预检与错误子串到界面动作的映射。
 */
internal object SyncKeyModel {
    const val TITLE = "同步密钥"
    const val DESC = "加密同步与互联的全部内容"
    const val CHANGE_TITLE = "更换"
    const val CHANGE_BTN = "更换"
    const val PAGE_HINT = "加密同步与互联的全部内容"
    const val INFO = "密钥相同的设备属于同一个圈；数据同步与设备互联共用这把密钥。" +
        "它能解开你的同步数据，请离线保存，不要发给他人；丢失后已同步的数据将无法解开。"
    const val OWN_TITLE = "本机密钥"
    const val COPY_ROW = "复制密钥"
    const val CIRCLE_ROW = "互通圈"
    const val SAVE_NOTE = "请离线保存，丢失后已同步的数据无法解开"
    const val LOADING = "正在读取…"
    const val USE_OTHER = "使用其他密钥…"
    const val USE_EXISTING = "使用已有密钥…"
    const val GENERATE_ROW = "生成密钥"
    const val GENERATE_DESC = "本机随机生成，不碰存储"
    const val RESET_ROW = "重置远端"
    const val RESET_ROW_DESC = "本机已在用同步库，换密钥要清空远端"
    const val NONE_DESC = "还没有密钥"
    const val COPY_TOAST = "密钥能解开你的同步数据，勿发给他人"
    const val GENERATE = "生成"
    const val SPECIFY = "指定密钥…"
    const val DIALOG_HINT = "粘贴 52 字符的同步密钥，空格与连字符会自动忽略。密钥相同的设备会进入同一个圈。"
    const val LEAVE_CIRCLE_TITLE = "离开当前互联圈"
    const val LEAVE_CIRCLE_TEXT = "设置后本机会离开当前互通圈，与原来圈里的设备不再互通。"
    const val LOCKED_NOTE = "本机已在用同步库，换密钥要走「重置远端」；它会清空远端数据，不能直接改。"
    const val LOCKED_GO = "去重置远端"
    const val SAME_TEXT = "与本机现用的密钥相同，无需更改"
    const val SET_OK = "已设置同步密钥"
    const val RESET_KEY_LABEL = "使用指定密钥（可选，留空则随机生成）"
    const val RESET_KEY_HINT = "指定后，其他设备粘贴这把密钥即可加入新库。"
    const val OWN_KEY = "使用已有密钥"
    const val OWN_KEY_HINT = "粘贴一把已有的同步密钥来建库，不再随机生成。"

    /** 密钥应有的字符数（base32，无连字符） */
    const val KEY_CHARS = 52

    /** 核心错误里的识别片段（错误是纯字符串，按子串识别） */
    const val FRAG_LOCKED = "重置远端"
    const val FRAG_CONFIRM = "confirm_leave_circle"
    const val FRAG_WEAK = "太规律"
    const val FRAG_LEN = "同步密钥长度不对"
    const val FRAG_CHARS = "同步密钥含非法字符"

    /** 区块出现的条件：数据同步开着、设备互联总开关开着，或本机已有密钥 */
    fun visible(dataSyncOn: Boolean, hubOn: Boolean, state: KeyState): Boolean =
        dataSyncOn || hubOn || state != KeyState.NONE

    /** 各状态下可用的操作 */
    data class Actions(
        val reveal: Boolean,
        val copy: Boolean,
        val generate: Boolean,
        /** 直接指定（`set_key`） */
        val specify: Boolean,
        /** 已锁定：指定密钥只能走「重置远端」 */
        val specifyViaReset: Boolean,
    )

    fun actions(state: KeyState): Actions = when (state) {
        KeyState.NONE -> Actions(reveal = false, copy = false, generate = true, specify = true, specifyViaReset = false)
        KeyState.FREE, KeyState.CIRCLE -> Actions(reveal = true, copy = true, generate = false, specify = true, specifyViaReset = false)
        KeyState.LOCKED -> Actions(reveal = true, copy = true, generate = false, specify = false, specifyViaReset = true)
    }

    /** 「服务器」卡里条目的说明：没有密钥时说没有，其余用统一描述 */
    fun entryDesc(state: KeyState): String = if (state == KeyState.NONE) NONE_DESC else DESC

    /** 「更换」卡里的行 */
    enum class ChangeRow { GENERATE, SPECIFY, RESET }

    /** 没密钥：生成或用已有的；有密钥：用其他的；已锁定：只能重置远端 */
    fun changeRows(state: KeyState): List<ChangeRow> = when (state) {
        KeyState.NONE -> listOf(ChangeRow.GENERATE, ChangeRow.SPECIFY)
        KeyState.FREE, KeyState.CIRCLE -> listOf(ChangeRow.SPECIFY)
        KeyState.LOCKED -> listOf(ChangeRow.RESET)
    }

    /** 密钥遮罩（沿用「查看…」页的样式） */
    fun mask(key: String): String = SyncModel.maskKey(key)

    /** 显示用的完整密钥：去掉原有分隔，每 4 位一组、空格隔开（窄屏可在组间换行）；复制仍用原串 */
    fun grouped(key: String): String =
        key.filter { it.isLetterOrDigit() }.chunked(4).joinToString(" ")

    /** 预检结果：[Ok] 带整理后的 52 字符大写串 */
    sealed interface Check {
        data class Ok(val key: String) : Check
        data class Bad(val reason: String) : Check
    }

    /** 去掉空白与各种连字符、转大写，再查长度与字符集（base32：A-Z、2-7）；弱密钥由核心判定 */
    fun precheck(input: String): Check {
        val norm = input.filter { !it.isWhitespace() && it !in "-－—–" }.uppercase()
        return when {
            norm.isEmpty() -> Check.Bad("请粘贴同步密钥")
            norm.any { it !in 'A'..'Z' && it !in '2'..'7' } -> Check.Bad(FRAG_CHARS)
            norm.length != KEY_CHARS -> Check.Bad("$FRAG_LEN（应为 $KEY_CHARS 个字符，现在 ${norm.length} 个）")
            else -> Check.Ok(norm)
        }
    }

    /** 点「指定」后该做什么 */
    sealed interface SpecifyPlan {
        data class Invalid(val reason: String) : SpecifyPlan
        /** 直接发 `set_key` */
        data class Send(val key: String, val confirm: Boolean) : SpecifyPlan
        /** 在互联圈里：先问「离开当前互联圈」，确认后带 `confirm` 发 */
        data class AskLeave(val key: String) : SpecifyPlan
        /** 已锁定：不直调 `set_key`，带着密钥去「重置远端」 */
        data class ToReset(val key: String) : SpecifyPlan
    }

    fun planSpecify(state: KeyState, input: String): SpecifyPlan {
        val c = precheck(input)
        if (c is Check.Bad) return SpecifyPlan.Invalid(c.reason)
        val key = (c as Check.Ok).key
        return when (state) {
            KeyState.LOCKED -> SpecifyPlan.ToReset(key)
            KeyState.CIRCLE -> SpecifyPlan.AskLeave(key)
            KeyState.NONE, KeyState.FREE -> SpecifyPlan.Send(key, confirm = false)
        }
    }

    fun setKeyArgs(key: String, confirm: Boolean): String {
        val o = JSONObject().put("key", key)
        if (confirm) o.put("confirm", true)
        return o.toString()
    }

    /** 向导建库：给了密钥就用它，没给（空）由核心随机生成 */
    fun createKeyArgs(key: String?): String = JSONObject().apply { if (!key.isNullOrEmpty()) put("key", key) }.toString()

    /** 重置远端的参数：`confirm` 恒带，指定的密钥可空（空 = 随机） */
    fun resetArgs(key: String?): String =
        JSONObject().put("confirm", true).apply { if (!key.isNullOrEmpty()) put("key", key) }.toString()

    /** 重置页里的指定密钥输入：留空合法，非空要过预检；返回整理后的密钥（空串 = 随机）或错误 */
    fun resetKeyCheck(input: String): Check = if (input.isBlank()) Check.Ok("") else precheck(input)

    /** 核心失败文案对应的界面动作 */
    enum class Fail { LOCKED, NEED_CONFIRM, WEAK, FORMAT, OTHER }

    fun classify(error: String): Fail = when {
        FRAG_CONFIRM in error -> Fail.NEED_CONFIRM
        FRAG_WEAK in error -> Fail.WEAK
        FRAG_LEN in error || FRAG_CHARS in error -> Fail.FORMAT
        FRAG_LOCKED in error -> Fail.LOCKED
        else -> Fail.OTHER
    }

    /** `set_key` 回执：`same` 为真说明与现用密钥一致、什么都没改 */
    fun setResultText(reply: String?): String {
        val same = reply?.let { runCatching { JSONObject(it).optBoolean("same") }.getOrNull() } == true
        return if (same) SAME_TEXT else SET_OK
    }

    /** 失败提示：核心文案原样显示（带动作名前缀的通用格式交给 [SyncModel.failureText]） */
    fun failText(error: String): String = SyncModel.failureText("指定同步密钥", error).first
}
