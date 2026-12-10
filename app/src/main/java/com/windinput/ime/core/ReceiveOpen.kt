package com.windinput.ime.core

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import android.widget.Toast
import com.windinput.ime.R
import com.windinput.ime.WindInputApp

/**
 * 点「已收到」通知（或应用内打开已收文件）时怎么打开：默认让文件管理器定位到接收目录，
 * 也可改成直接打开文件。选哪几种 Intent、按什么顺序回退，都在这里的纯函数里定。
 */
object ReceiveOpen {

    const val KEY = "ui.android.receive_open"
    const val MODE_DIR = "dir"
    const val MODE_FILE = "file"

    /** 设置里的选项文案，与 [MODE_DIR]、[MODE_FILE] 同序 */
    val LABELS = listOf("所在目录", "文件")

    /** 不认识的值都按默认「所在目录」 */
    fun normalize(raw: String?): String = if (raw == MODE_FILE) MODE_FILE else MODE_DIR

    /** 逐个尝试的打开方式，第一个有应用处理的生效 */
    sealed class Step {
        /** 小米 / Redmi / POCO 文件管理：`miui.intent.action.OPEN` + `explorer_path`（国内版小米真机验证过） */
        data class VendorXiaomi(val pkg: String) : Step()

        /** 其它厂商文件管理：指定包的目录 `ACTION_VIEW`（未在真机验证，失败即落到下一步） */
        data class VendorView(val pkg: String) : Step()

        /** `ACTION_VIEW` + 外部存储目录的文档 URI（`vnd.android.document/directory`） */
        object DIR_VIEW : Step()

        /** 同一个目录 URI，指定系统「文件」应用（documentsui） */
        object DIR_VIEW_DOCUMENTSUI : Step()

        /** 系统下载列表（API 29+ 接收目录就在下载里） */
        object DOWNLOADS_LIST : Step()

        /** 直接打开文件 */
        object FILE_VIEW : Step()
    }

    const val XIAOMI_CN = "com.android.fileexplorer"
    const val XIAOMI_GLOBAL = "com.mi.android.globalFileexplorer"
    private const val XIAOMI_CN_ACTIVITY = "com.android.fileexplorer.activity.FileActivity"
    private const val XIAOMI_ACTION_OPEN = "miui.intent.action.OPEN"

    /** 尽力而为的厂商文件管理包名（华为、OPPO/一加、vivo、三星），未在真机验证 */
    val OTHER_VENDOR_PKGS = listOf(
        "com.huawei.hidisk",
        "com.coloros.filemanager",
        "com.android.filemanager",
        "com.sec.android.app.myfiles",
    )

    /** 清单 queries 里要声明的全部厂商包 */
    val VENDOR_PKGS = listOf(XIAOMI_CN, XIAOMI_GLOBAL) + OTHER_VENDOR_PKGS

    /** 厂商专用步，按已安装的包挑；没有就为空 */
    fun vendorSteps(installed: Set<String>): List<Step> = buildList {
        for (p in listOf(XIAOMI_CN, XIAOMI_GLOBAL)) if (p in installed) add(Step.VendorXiaomi(p))
        for (p in OTHER_VENDOR_PKGS) if (p in installed) add(Step.VendorView(p))
    }

    /** `hasFile` 为 false（只开接收目录、没有具体文件）时不含直接打开文件的方式 */
    fun plan(mode: String?, sdk: Int, hasFile: Boolean = true, installed: Set<String> = emptySet()): List<Step> =
        if (normalize(mode) == MODE_FILE && hasFile) {
            listOf(Step.FILE_VIEW)
        } else {
            buildList {
                addAll(vendorSteps(installed))
                add(Step.DIR_VIEW)
                add(Step.DIR_VIEW_DOCUMENTSUI)
                if (sdk >= Build.VERSION_CODES.Q) add(Step.DOWNLOADS_LIST)
                if (hasFile) add(Step.FILE_VIEW)
            }
        }

    /** 按顺序逐步尝试，第一个成功的即停；`launch` 返回 false 表示这步没有应用处理 */
    fun runChain(steps: List<Step>, launch: (Step) -> Boolean): Boolean = steps.any(launch)

    /** 接收目录在主存储里的文档号（`primary:` 后接相对路径） */
    fun dirDocumentId(sdk: Int, pkg: String): String =
        "primary:" + dirRelativePath(sdk, pkg)

    private fun dirRelativePath(sdk: Int, pkg: String): String =
        if (sdk >= Build.VERSION_CODES.Q) ReceiveStore.RELATIVE_PATH else "Android/media/$pkg/${ReceiveStore.FOLDER}"

    /** 接收目录的真实文件系统路径，`root` 一般是 `/storage/emulated/0` */
    fun dirFsPath(root: String, sdk: Int, pkg: String): String = root.trimEnd('/') + "/" + dirRelativePath(sdk, pkg)

    const val DOCUMENTSUI = "com.google.android.documentsui"
    private const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"
    private const val DIR_MIME = "vnd.android.document/directory"
    private const val ACTION_VIEW_DOWNLOADS = "android.intent.action.VIEW_DOWNLOADS"

    private fun intentFor(ctx: Context, step: Step, uri: Uri?, mime: String): Intent {
        val dirUri = DocumentsContract.buildDocumentUri(
            EXTERNAL_STORAGE_AUTHORITY,
            dirDocumentId(Build.VERSION.SDK_INT, ctx.packageName),
        )
        val i = when (step) {
            is Step.VendorXiaomi -> {
                val path = dirFsPath(Environment.getExternalStorageDirectory().path, Build.VERSION.SDK_INT, ctx.packageName)
                Intent(XIAOMI_ACTION_OPEN).setData(Uri.parse("file://$path")).putExtra("explorer_path", path).also {
                    // 国内版类名真机验证过；国际版类名不确定，只指定包让系统在包内解析
                    if (step.pkg == XIAOMI_CN) it.setClassName(step.pkg, XIAOMI_CN_ACTIVITY) else it.setPackage(step.pkg)
                }
            }
            is Step.VendorView -> Intent(Intent.ACTION_VIEW).setDataAndType(dirUri, DIR_MIME).setPackage(step.pkg)
            Step.DIR_VIEW -> Intent(Intent.ACTION_VIEW).setDataAndType(dirUri, DIR_MIME)
            Step.DIR_VIEW_DOCUMENTSUI -> Intent(Intent.ACTION_VIEW).setDataAndType(dirUri, DIR_MIME).setPackage(DOCUMENTSUI)
            Step.DOWNLOADS_LIST -> Intent(ACTION_VIEW_DOWNLOADS)
            Step.FILE_VIEW -> Intent(Intent.ACTION_VIEW).setDataAndType(uri ?: Uri.EMPTY, mime)
        }
        return i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /** 按设置里的方式打开；全部失败给 Toast，不抛异常。返回是否打开了 */
    fun open(ctx: Context, uri: Uri, mime: String): Boolean =
        open(ctx, uri, mime, UserConfig((ctx.applicationContext as WindInputApp).dataDirs.keyboardConfigFile).getString(KEY, MODE_DIR))

    /** 打开接收文件夹（接收页的入口，不依赖设置里的方式） */
    fun openFolder(ctx: Context): Boolean = open(ctx, null, "*/*", MODE_DIR)

    /** 直接打开文件（接收页的记录项） */
    fun openFile(ctx: Context, uri: Uri, mime: String): Boolean = open(ctx, uri, mime, MODE_FILE)

    private fun open(ctx: Context, uri: Uri?, mime: String, mode: String?): Boolean {
        val pm = ctx.packageManager
        val installed = VENDOR_PKGS.filterTo(HashSet()) { p ->
            try {
                pm.getPackageInfo(p, 0)
                true
            } catch (e: Exception) {
                false
            }
        }
        val ok = runChain(plan(mode, Build.VERSION.SDK_INT, hasFile = uri != null, installed = installed)) { step ->
            try {
                ctx.startActivity(intentFor(ctx, step, uri, mime))
                true
            } catch (e: ActivityNotFoundException) {
                false
            } catch (e: SecurityException) {
                false
            }
        }
        if (ok) return true
        Toast.makeText(ctx, R.string.transfer_open_failed, Toast.LENGTH_LONG).show()
        return false
    }
}

/** 通知点击的透明跳板：通知不能直接带回退链，由它按 [ReceiveOpen.plan] 逐个试 */
class ReceiveOpenActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent?.data
        if (uri != null) ReceiveOpen.open(this, uri, intent.type ?: "application/octet-stream")
        finish()
    }
}
