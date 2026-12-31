package com.surge.dm.util

import java.text.DateFormat
import java.util.Date
import java.util.Locale

fun formatBytes(bytes: Long): String {
    if (bytes < 0) return "?"
    if (bytes < 1024) return "$bytes B"
    val units = arrayOf("KB", "MB", "GB", "TB")
    var v = bytes / 1024.0
    var i = 0
    while (v >= 1024 && i < units.size - 1) { v /= 1024; i++ }
    return when {
        v >= 100 -> String.format(Locale.US, "%.0f %s", v, units[i])
        v >= 10 -> String.format(Locale.US, "%.1f %s", v, units[i])
        else -> String.format(Locale.US, "%.2f %s", v, units[i])
    }
}

fun formatSpeed(bytesPerSec: Long): String = formatBytes(bytesPerSec) + "/s"

fun formatDuration(seconds: Long): String = when {
    seconds < 60 -> "${seconds}s"
    seconds < 3600 -> "${seconds / 60}m ${seconds % 60}s"
    seconds < 86400 -> "${seconds / 3600}h ${(seconds % 3600) / 60}m"
    else -> "${seconds / 86400}d ${(seconds % 86400) / 3600}h"
}

fun formatEta(remaining: Long, speed: Long): String? {
    if (speed <= 0 || remaining <= 0) return null
    return formatDuration(remaining / speed) + " left"
}

fun formatDate(millis: Long): String =
    if (millis <= 0) "—" else DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(millis))

fun sanitizeFileName(name: String): String {
    val clean = name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().trim('.').ifBlank { "download" }
    if (clean.length <= 150) return clean
    // Shorten the name but keep the extension.
    val ext = Regex("\\.[A-Za-z0-9]{1,6}$").find(clean)?.value.orEmpty()
    return clean.take(150 - ext.length).trimEnd() + ext
}

/** What a link goes on with: everything but spaces, quotes and brackets around it, and invisible characters. */
internal const val IN_LINK = "[^\\s<>\"“”„«»，。、；）】」』\\u200B-\\u200F\\u2060\\uFEFF]"

fun extractUrl(text: String): String? =
    Regex("(magnet:\\?$IN_LINK+|https?://$IN_LINK+)", RegexOption.IGNORE_CASE).find(text)?.value?.let(::withoutEnd)?.let {
        val scheme = it.substringBefore(':')
        scheme.lowercase() + it.removePrefix(scheme)
    }

/** Without what belongs to the sentence around the link. A bracket that was opened in the link stays. */
internal fun withoutEnd(link: String): String {
    var s = link
    while (s.isNotEmpty()) {
        val last = s.last()
        val open = when (last) { ')' -> '('; ']' -> '['; else -> null }
        if (if (open != null) s.count { it == open } >= s.count { it == last } else last !in "'’,.;:!…") break
        s = s.dropLast(1)
    }
    return s
}

fun isMagnet(text: String) = text.trim().startsWith("magnet:?", ignoreCase = true)

/**
 * Cleans up a magnet link copied from a web page or a message: "&amp;" left over from HTML would
 * turn "&amp;tr=" into an unknown key and silently drop every tracker; line breaks and spaces get in too.
 */
fun normalizeMagnet(text: String): String {
    var m = text.trim()
    if (!isMagnet(m)) return m
    m = m.replace(Regex("[\\r\\n\\t]+"), "").replace(" ", "%20")
    while (m.contains("&amp;", ignoreCase = true)) m = m.replace("&amp;", "&", ignoreCase = true)
    m = m.replace("&#38;", "&").replace("&#038;", "&")
    return m
}

/** Reads dn (display name) and the info hash out of a magnet link. */
data class MagnetInfo(val name: String?, val hash: String?, val trackers: Int)

fun parseMagnet(uri: String): MagnetInfo? {
    if (!isMagnet(uri)) return null
    val params = uri.substringAfter('?').split('&').mapNotNull {
        val k = it.substringBefore('=', "")
        val v = it.substringAfter('=', "")
        if (k.isEmpty()) null else k to runCatching { java.net.URLDecoder.decode(v, "UTF-8") }.getOrDefault(v)
    }
    val hash = params.firstOrNull { it.first == "xt" }?.second?.substringAfterLast(':')
    return MagnetInfo(params.firstOrNull { it.first == "dn" }?.second, hash, params.count { it.first == "tr" })
}

/** A time of day the way the phone shows it ("1:00 AM" or "01:00"). */
fun formatClock(ctx: android.content.Context?, at: Long): String =
    (ctx?.let { android.text.format.DateFormat.getTimeFormat(it) } ?: DateFormat.getTimeInstance(DateFormat.SHORT)).format(Date(at))

/** [minutes] past midnight as a time of day ("7:00 AM" or "07:00"). */
fun formatMinutes(ctx: android.content.Context, minutes: Int): String {
    val c = java.util.Calendar.getInstance().apply {
        set(java.util.Calendar.HOUR_OF_DAY, minutes / 60)
        set(java.util.Calendar.MINUTE, minutes % 60)
    }
    return formatClock(ctx, c.timeInMillis)
}

/** "at 1:00 AM", "tomorrow at 1:00 AM", or "on Sat at 1:00 AM" for a moment in the next few days. */
fun formatWhen(ctx: android.content.Context?, at: Long, now: Long = System.currentTimeMillis()): String {
    fun day(t: Long) = java.util.Calendar.getInstance().apply { timeInMillis = t }.let { it.get(java.util.Calendar.YEAR) * 400 + it.get(java.util.Calendar.DAY_OF_YEAR) }
    val clock = formatClock(ctx, at)
    return when (day(at) - day(now)) {
        0 -> "at $clock"
        1 -> "tomorrow at $clock"
        else -> "on ${java.text.SimpleDateFormat("EEE", java.util.Locale.getDefault()).format(java.util.Date(at))} at $clock"
    }
}
