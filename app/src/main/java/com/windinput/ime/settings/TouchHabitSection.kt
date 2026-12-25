package com.windinput.ime.settings

import android.widget.Toast
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Card
import uniffi.wind_android.ConfigException

/**
 * 「纠错与提示」页底部的学习数据：「适应我的按键习惯」记下的落点，可清空。
 *
 * 换了握姿、换了人用，或觉得纠错被学偏了，用户只想重置这一项——词库、词频、联想不动。
 * 写法同 [AssocLearningSection]。
 */
@Composable
internal fun TouchHabitSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var count by remember { mutableStateOf<Long?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var confirm by remember { mutableStateOf(false) }

    LaunchedEffect(reload) {
        count = withContext(Dispatchers.IO) {
            runCatching { CoreAccess.obtainCore(context)?.touchHabitCount()?.toLong() }.getOrNull()
        }
    }
    val n = count ?: return
    if (confirm) {
        ConfirmDialog(
            title = "清空按键习惯",
            text = "记下的按键落点全部删除，之后从头学起，不能恢复。词库、词频、联想不受影响。",
            confirmText = "清空",
            danger = true,
            onConfirm = {
                confirm = false
                scope.launch {
                    val message = withContext(Dispatchers.IO) {
                        val core = CoreAccess.obtainCore(context) ?: return@withContext "输入法核心未就绪"
                        try {
                            core.touchHabitClear()
                            "已清空按键习惯"
                        } catch (e: ConfigException) {
                            (e as? ConfigException.Rejected)?.reason ?: e.toString()
                        } catch (e: Exception) {
                            "操作失败：${e.message ?: e}"
                        }
                    }
                    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                    reload++
                }
            },
            onDismiss = { confirm = false },
        )
    }

    SectionTitle("学习数据")
    Card(modifier = Modifier.fillMaxWidth()) {
        NavRow(
            "清空按键习惯",
            touchHabitSummary(n),
            icon = SettingsIcons.clear,
        ) {
            if (n > 0L) confirm = true
        }
    }
}

/** 模型只留最近一段按键，数到上限就不再涨，所以多了只说「最近的」。 */
internal fun touchHabitSummary(n: Long): String = when {
    n == 0L -> "还没有记下按键落点"
    n < TOUCH_HABIT_WINDOW -> "已记下 $n 次按键的落点"
    else -> "已记下最近 $TOUCH_HABIT_WINDOW 次按键的落点"
}

/** 核心侧模型的滑动窗口大小（`wind-engine` 的 `TouchModel::WINDOW`） */
private const val TOUCH_HABIT_WINDOW = 400L
