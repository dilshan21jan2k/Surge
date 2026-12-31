package com.surge.dm

import com.surge.dm.util.Tombstone
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reading Android's record of a native crash, put together here the way debuggerd does. */
class TombstoneTest {
    private class Proto {
        private val out = ByteArrayOutputStream()
        private fun varint(v: Long) { var n = v; while (n and 0x7f.inv() != 0L) { out.write((n and 0x7f or 0x80).toInt()); n = n ushr 7 }; out.write(n.toInt()) }
        fun num(field: Int, v: Long) = apply { varint(field * 8L); varint(v) }
        fun bytes(field: Int, b: ByteArray) = apply { varint(field * 8L + 2); varint(b.size.toLong()); out.write(b) }
        fun text(field: Int, s: String) = bytes(field, s.toByteArray())
        fun msg(field: Int, p: Proto) = bytes(field, p.done())
        fun done(): ByteArray = out.toByteArray()
    }

    private fun frame(pc: Long, file: String, function: String = "", offset: Long = 0, build: String = "") = Proto().num(1, pc).num(2, pc + 0x7000000000)
        .apply { if (function.isNotEmpty()) text(4, function).num(5, offset) }.text(6, file).apply { if (build.isNotEmpty()) text(8, build) }

    private fun thread(id: Long, name: String, vararg frames: Proto) = Proto().num(1, id).msg(2, Proto().num(1, id).text(2, name)
        .msg(3, Proto().text(1, "x0").num(2, -1)).apply { frames.forEach { msg(4, it) } }.msg(5, Proto().text(1, "x1").bytes(4, ByteArray(256) { 0xE2.toByte() })))

    private val app = "/data/app/~~x==/com.surge.dm-y==/lib/arm64/libtorrent4j.so"

    @Test fun tellsWhereItCrashed() {
        val t = Proto().num(1, 1).text(2, "maker/device/build").text(4, "2026-12-25 11:30:13").num(5, 100).num(6, 420).num(7, 10234).num(20, 95)
            .text(9, "com.surge.dm")
            .msg(10, Proto().num(1, 6).text(2, "SIGABRT").num(3, -1).text(4, "SI_QUEUE"))
            .text(14, "Scudo ERROR: invalid chunk state when deallocating address 0x200007cabe794d0\n")
            .msg(15, Proto().text(1, "[Scudo]: Double Free, 0 bytes into a 64-byte allocation"))
        // The thread that crashed comes last, behind more than the 96 KB that Surge used to read.
        repeat(400) { t.msg(16, thread(1000L + it, "binder:$it", frame(0xabc, "/system/lib64/libbinder.so"), frame(0xdef, "/system/lib64/libutils.so"))) }
        t.msg(16, thread(419, "libtorrent-disk", frame(0x1f0, "/apex/com.android.runtime/lib64/bionic/libc.so", "syscall", 28), frame(0x99, app)))
        t.msg(16, thread(420, "libtorrent-netw", frame(0x5d0a4, "/apex/com.android.runtime/lib64/bionic/libc.so", "abort", 164, "0123456789abcdef0123"), frame(0x4711, app)))
        t.msg(17, Proto().num(1, 1).text(7, "/some/file"))

        val bytes = Tombstone.read(ByteArrayInputStream(t.done()))
        assertTrue("size ${bytes.size}", bytes.size > 96 * 1024)
        val text = Tombstone.describe(bytes)!!
        assertEquals(
            """
            Processor: arm64, Surge had been running for 95 s
            Signal: 6 (SIGABRT), code -1 (SI_QUEUE)
            Message: Scudo ERROR: invalid chunk state when deallocating address 0x200007cabe794d0
            Cause: [Scudo]: Double Free, 0 bytes into a 64-byte allocation

            Crashed thread: libtorrent-netw (420)
              #00 pc 00000005d0a4  /apex/com.android.runtime/lib64/bionic/libc.so (abort+164) [0123456789ab]
              #01 pc 000000004711  $app

            Thread: libtorrent-disk (419)
              #00 pc 0000000001f0  /apex/com.android.runtime/lib64/bionic/libc.so (syscall+28)
              #01 pc 000000000099  $app
            """.trimIndent() + "\n",
            text,
        )
        assertFalse("binder" in text)
    }

    /** One that Android 14 itself wrote, about a program of its own. */
    @Test fun readsARealOne() {
        val text = Tombstone.describe(Tombstone.read(javaClass.getResourceAsStream("/crash/android14.pb")!!))!!
        val libc = "/apex/com.android.runtime/lib64/bionic/libc.so"
        assertEquals(
            """
            Processor: x86_64, Surge had been running for 6 s
            Signal: 11 (SIGSEGV), code 0 (SI_USER)

            Crashed thread: sleep (2074)
              #00 pc 0000000b8c97  $libc (nanosleep+7) [fa337969c798]
              #01 pc 000000051523  /system/bin/toybox (sleep_main+76) [89e7895a5eb9]
              #02 pc 00000003a3e6  /system/bin/toybox (toy_exec_which+60) [89e7895a5eb9]
              #03 pc 000000039ce9  /system/bin/toybox (toybox_main+122) [89e7895a5eb9]
              #04 pc 00000003a44a  /system/bin/toybox (main+94) [89e7895a5eb9]
              #05 pc 0000000529ef  $libc (__libc_init+95) [fa337969c798]
            """.trimIndent() + "\n",
            text,
        )
    }

    @Test fun anythingElseIsNoTombstone() {
        assertNull(Tombstone.describe(ByteArray(0)))
        assertNull(Tombstone.describe("*** *** *** just some text, line one\n".toByteArray()))
        assertNull(Tombstone.describe(Proto().num(1, 1).text(2, "cut off").done().dropLast(3).toByteArray()))
    }
}
