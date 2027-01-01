package com.surge.dm.util

import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import android.provider.Settings
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import java.io.File

object Storage {
    private val root: String get() = Environment.getExternalStorageDirectory().path

    val defaultDir: String
        get() = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Surge").path

    /** Turns a folder picked in the system picker into a real path (device storage and SD cards). */
    fun treeUriToPath(uri: Uri): String? {
        if (uri.authority != "com.android.externalstorage.documents") return null
        val docId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull() ?: return null
        val volume = docId.substringBefore(':')
        val rel = docId.substringAfter(':', "")
        val base = if (volume.equals("primary", ignoreCase = true)) root else "/storage/$volume"
        return if (rel.isEmpty()) base else "$base/$rel"
    }

    /**
     * Makes the folder if it isn't there. True if it is there afterwards, no matter who made it: several downloads
     * often start in the same moment, and "couldn't make it" can just mean that another one was faster.
     */
    @Synchronized fun folder(dir: File): Boolean = dir.isDirectory || dir.mkdirs() || dir.isDirectory

    fun canWrite(dir: String): Boolean = runCatching {
        val d = File(dir)
        folder(d)
        val probe = File(d, ".surge-${System.nanoTime()}.tmp")
        val ok = probe.createNewFile()
        probe.delete()
        ok
    }.getOrDefault(false)

    fun hasAllFilesAccess(): Boolean =
        Build.VERSION.SDK_INT < 30 || runCatching { Environment.isExternalStorageManager() }.getOrDefault(false)

    fun allFilesAccessIntent(ctx: Context): Intent =
        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}"))

    /** "name.ext", or "name (1).ext" etc. if that is taken. */
    fun uniqueFile(dir: File, name: String): File {
        fun free(f: File) = !f.exists() && !File(f.path + ".surge").exists()
        val first = File(dir, name)
        if (free(first)) return first
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (true) {
            val f = File(dir, "$base ($i)$ext")
            if (free(f)) return f
            i++
        }
    }

    fun pretty(path: String): String {
        val p = when {
            path.startsWith(root) -> "Internal storage" + path.removePrefix(root)
            path.startsWith("/storage/emulated/0") -> "Internal storage" + path.removePrefix("/storage/emulated/0")
            path.startsWith("/sdcard") -> "Internal storage" + path.removePrefix("/sdcard")
            path.startsWith("/storage/") -> "SD card/" + path.removePrefix("/storage/").substringAfter('/')
            else -> path
        }
        return p.trim('/').replace("/", " › ")
    }

    fun freeSpace(dir: String): Long {
        var f: File? = File(dir)
        while (f != null && !f.exists()) f = f.parentFile
        return runCatching { StatFs((f ?: File(root)).path).availableBytes }.getOrDefault(-1)
    }

    fun totalSpace(dir: String): Long {
        var f: File? = File(dir)
        while (f != null && !f.exists()) f = f.parentFile
        return runCatching { StatFs((f ?: File(root)).path).totalBytes }.getOrDefault(-1)
    }

    fun uriFor(ctx: Context, file: File): Uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", file)

    fun mimeOf(name: String, fallback: String? = null): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            ?: fallback ?: "application/octet-stream"

    fun scan(ctx: Context, file: File) {
        val paths = if (file.isDirectory) file.walkTopDown().filter { it.isFile }.map { it.path }.toList().toTypedArray()
        else arrayOf(file.path)
        if (paths.isNotEmpty()) MediaScannerConnection.scanFile(ctx, paths, null, null)
    }

    /**
     * Ways to show a folder, best first. The system Files app (DocumentsUI) opens a folder from its
     * document link; no read grant is attached, since Surge doesn't own that link and Android refuses
     * the whole request if it tries to pass one on.
     */
    fun folderIntents(dir: String): List<Intent> {
        val path = dir.trimEnd('/')
        val docId = when {
            path == root || path.startsWith("$root/") -> "primary:" + path.removePrefix(root).trimStart('/')
            path == "/sdcard" || path.startsWith("/sdcard/") -> "primary:" + path.removePrefix("/sdcard").trimStart('/')
            path.startsWith("/storage/") -> path.removePrefix("/storage/").let { it.substringBefore('/') + ":" + it.substringAfter('/', "") }
            else -> null
        }
        val list = mutableListOf<Intent>()
        if (docId != null) {
            val uri = DocumentsContract.buildDocumentUri(EXTERNAL_DOCS, docId)
            fun view() = Intent(Intent.ACTION_VIEW).setDataAndType(uri, DocumentsContract.Document.MIME_TYPE_DIR)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            FILES_APPS.forEach { list += view().setPackage(it) }
            list += view()
        }
        // Samsung My Files.
        list += Intent("samsung.myfiles.intent.action.LAUNCH_MY_FILES")
            .putExtra("samsung.myfiles.intent.extra.START_PATH", path)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // Many third-party file managers.
        list += Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(path), "resource/folder")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return list
    }

    /** Opens the phone's file manager at its start page, for when no app can open the exact folder. */
    fun filesAppIntent(): Intent =
        Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_FILES).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private const val EXTERNAL_DOCS = "com.android.externalstorage.documents"
    private val FILES_APPS = listOf("com.google.android.documentsui", "com.android.documentsui")
}
