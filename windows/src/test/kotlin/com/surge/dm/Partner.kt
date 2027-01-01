package com.surge.dm

import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.surge.dm.engine.link.Device
import com.surge.dm.engine.link.Hub
import com.surge.dm.engine.link.Incoming
import com.surge.dm.engine.link.Invitation
import com.surge.dm.engine.link.LinkHost
import com.surge.dm.engine.link.Offer
import com.surge.dm.engine.link.Outgoing
import com.surge.dm.engine.link.Pack
import com.surge.dm.engine.link.Part
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Another device, for trying Surge by hand. It keeps what it's sent, and does what it reads:
 * "scan PICTURE" joins with the code in a screenshot, "show" shows a code, "type DIGITS" joins with them, "back" and "share" return the last download.
 */
object Partner {
    private val dir = File(System.getProperty("surge.partner", "partner"))
    private val came = CopyOnWriteArrayList<Pair<Offer, List<File>>>()
    private val host = object : LinkHost {
        override val name = System.getProperty("surge.partner.name", "Pixel 8"); override val kind = System.getProperty("surge.partner.kind", Device.PHONE); override val version = "1"
        override fun receive(from: Device, offer: Offer): Incoming {
            println("asked by ${from.name}: ${offer.item} ${offer.parts.map { "${it.role} ${it.size}" }} only the link: ${offer.linkOnly}")
            val folder = File(dir, "came${System.nanoTime()}").apply { mkdirs() }
            return object : Incoming {
                override val title = offer.item.optString("fileName"); override val files = offer.parts.indices.map { File(folder, "$it") }
                override fun finish() { came += offer to files; println("arrived: ${files.map { it.length() }}") }
                override fun drop() { folder.deleteRecursively(); println("dropped") }
            }
        }
    }

    @JvmStatic fun main(args: Array<String>) {
        dir.mkdirs(); val hub = Hub(File(dir, "link.json"), host); hub.start()
        Thread { var was = ""; while (true) { val now = "online ${hub.online.value.size}, devices ${hub.devices.value.map { it.name }}, ${hub.transfers.all.value.map { "${it.title} ${it.phase} ${it.done}/${it.total} ${it.error.orEmpty()}" }}"; if (now != was) println(now); was = now; Thread.sleep(500) } }.apply { isDaemon = true }.start()
        while (true) {
            val (what, rest) = (readlnOrNull() ?: break).trim().let { it.substringBefore(' ') to it.substringAfter(' ', "") }
            try {
                when (what) {
                    "scan" -> {
                        val b = javax.imageio.ImageIO.read(File(rest)); val text = QRCodeReader().decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(b.width, b.height, b.getRGB(0, 0, b.width, b.height, null, 0, b.width))))).text
                        println("read a code of ${text.length} letters"); hub.join(Invitation.read(text)!!); println("linked")
                    }
                    "show" -> println("code ${hub.invite()?.code}")
                    "type" -> { hub.join(rest); println("linked") }
                    "back", "share" -> {
                        val (offer, files) = came.last()
                        hub.transfers.send(hub.devices.value.first { !it.gone }.id, object : Outgoing {
                            override val itemId = 1L; override val title = offer.item.optString("fileName"); override val move = what == "back"
                            override fun open() = Pack(offer.item, offer.parts.mapIndexed { i, p -> Part(p.role, p.size, p.name, p.index, p.ranges, files[i]) }, offer.linkOnly)
                            override fun delivered() = println("delivered"); override fun returned() = println("returned")
                        })
                    }
                    "" -> Unit
                    else -> println("?")
                }
            } catch (e: Exception) { println("$e") }
        }
        hub.stop(); System.exit(0)
    }
}
