package com.surge.dm.platform

import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/**
 * What the engine needs from the system it runs on. The engine is shared with Surge for Android, where these things
 * come with the phone; here are the same few, under the same names, for a computer.
 */
class Context(val filesDir: File, val cacheDir: File) {
    val applicationContext: Context get() = this
    val noBackupFilesDir: File get() = filesDir
    val assets = Assets()
    private val prefs = HashMap<String, SharedPreferences>()

    init { filesDir.mkdirs(); cacheDir.mkdirs() }

    @Suppress("UNUSED_PARAMETER")
    fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
        synchronized(prefs) { prefs.getOrPut(name) { SharedPreferences(File(filesDir, "$name.json")) } }

    /** Files that come with the program. */
    class Assets {
        fun open(name: String): InputStream = Context::class.java.getResourceAsStream("/$name") ?: throw java.io.FileNotFoundException(name)
    }

    companion object { const val MODE_PRIVATE = 0 }
}

/** Settings in a small file. A change is kept right away: a computer can lose power at any time. */
class SharedPreferences(private val file: File) {
    private val values: JSONObject = runCatching { JSONObject(file.readText()) }.getOrElse { JSONObject() }

    @Synchronized fun getInt(key: String, default: Int) = values.optInt(key, default)
    @Synchronized fun getLong(key: String, default: Long) = values.optLong(key, default)
    @Synchronized fun getBoolean(key: String, default: Boolean) = values.optBoolean(key, default)
    @Synchronized fun getString(key: String, default: String?): String? = if (values.has(key)) values.getString(key) else default
    fun edit() = Editor()

    inner class Editor {
        private val changes = LinkedHashMap<String, Any?>()
        fun putInt(key: String, v: Int) = apply { changes[key] = v }
        fun putLong(key: String, v: Long) = apply { changes[key] = v }
        fun putBoolean(key: String, v: Boolean) = apply { changes[key] = v }
        fun putString(key: String, v: String) = apply { changes[key] = v }
        fun remove(key: String) = apply { changes[key] = null }
        fun clear() = apply { synchronized(this@SharedPreferences) { values.keySet().forEach { changes[it] = null } } }
        fun commit() = apply()
        fun apply() = synchronized(this@SharedPreferences) {
            changes.forEach { (k, v) -> if (v == null) values.remove(k) else values.put(k, v) }
            runCatching { file.replaceText(values.toString(1)) }
            Unit
        }
    }
}

object SystemClock {
    /** Milliseconds that passed, whatever is done to the clock. */
    fun elapsedRealtime(): Long = System.nanoTime() / 1_000_000
}

/** For code that tests look into. */
annotation class VisibleForTesting

/**
 * Gives a file (or folder) another name, in place of one that may have that name already. Windows refuses this while
 * another program has the file open, and virus scanners open every new file for a moment: so it's tried for a while.
 */
fun File.moveTo(to: File): Boolean {
    val until = System.nanoTime() + 2_500_000_000L
    var wait = 15L
    while (true) {
        try {
            try { Files.move(toPath(), to.toPath(), ATOMIC_MOVE, REPLACE_EXISTING) }
            catch (_: AtomicMoveNotSupportedException) { return false } // another disk
            return true
        } catch (_: java.nio.file.NoSuchFileException) {
            return false
        } catch (e: java.io.IOException) {
            // Folders can't take the place of others.
            if (isDirectory && to.exists() || System.nanoTime() > until) return false
        }
        try { Thread.sleep(wait) } catch (e: InterruptedException) { Thread.currentThread().interrupt(); return false }
        wait = (wait * 2).coerceAtMost(300)
    }
}

/** Writes all of [text] or nothing: the old contents stay until the new ones are on the disk. */
fun File.replaceText(text: String) {
    val fresh = File("$path.tmp")
    java.io.FileOutputStream(fresh).use { it.write(text.toByteArray()); it.flush(); runCatching { it.fd.sync() } }
    if (!fresh.moveTo(this)) throw java.io.IOException("Can't write to $this")
}

/** The C libraries that come with Surge. */
object Native {
    val windows = System.getProperty("os.name").startsWith("Windows")
    private val loaded = HashSet<String>()

    fun file(name: String): File {
        val folder = System.getProperty("surge.native") ?: if (windows) "native/windows" else "native/linux"
        return File(folder, if (windows) "$name.dll" else "lib$name.so").absoluteFile
    }

    @Synchronized fun load(name: String) { if (loaded.add(name)) try { System.load(file(name).path) } catch (e: Throwable) { loaded.remove(name); throw e } }
}
