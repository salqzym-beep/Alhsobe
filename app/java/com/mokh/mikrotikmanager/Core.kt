package com.mokh.mikrotikmanager

import android.content.Context
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import java.io.*
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class Api(host: String, port: Int) : Closeable {
    private val socket = Socket().apply { connect(InetSocketAddress(host, port), 8000); soTimeout = 15000 }
    private val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
    private val out = BufferedOutputStream(socket.getOutputStream())

    private fun writeWord(s: String) {
        val b = s.toByteArray()
        val n = b.size
        val (v, size) = when {
            n < 0x80 -> n to 1
            n < 0x4000 -> (n or 0x8000) to 2
            n < 0x200000 -> (n or 0xC00000) to 3
            else -> (n or 0xE0000000.toInt()) to 4
        }
        for (i in size - 1 downTo 0) out.write(v shr (8 * i))
        out.write(b)
    }

    private fun readWord(): String {
        val f = input.readUnsignedByte()
        var (n, extra) = when {
            f < 0x80 -> f to 0
            f < 0xC0 -> (f and 0x3F) to 1
            f < 0xE0 -> (f and 0x1F) to 2
            f < 0xF0 -> (f and 0x0F) to 3
            else -> 0 to 4
        }
        repeat(extra) { n = (n shl 8) or input.readUnsignedByte() }
        return ByteArray(n).also { input.readFully(it) }.decodeToString()
    }

    fun run(vararg words: String): List<Map<String, String>> {
        words.forEach(::writeWord); out.write(0); out.flush()
        val rows = mutableListOf<Map<String, String>>()
        var error: String? = null
        while (true) {
            val s = generateSequence { readWord().ifEmpty { null } }.toList()
            val attrs = s.filter { it.startsWith("=") }
                .associate { it.drop(1).substringBefore('=') to it.drop(1).substringAfter('=') }
            when (s.firstOrNull()) {
                "!re" -> rows += attrs
                "!trap" -> error = attrs["message"] ?: "خطأ من الراوتر"
                "!fatal" -> throw IOException(s.drop(1).joinToString())
                "!done" -> { error?.let { throw IOException(it) }; return rows }
            }
        }
    }

    override fun close() = socket.close()
}

class Store(context: Context) {
    private val prefs = context.getSharedPreferences("secure", Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey("mm", null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder("mm", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build()
        return KeyGenerator.getInstance("AES", "AndroidKeyStore").apply { init(spec) }.generateKey()
    }

    fun put(name: String, value: String) {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        prefs.edit().putString(name, Base64.encodeToString(c.iv + c.doFinal(value.toByteArray()), Base64.NO_WRAP)).apply()
    }

    fun get(name: String, default: String = ""): String = try {
        val d = Base64.decode(prefs.getString(name, null)!!, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, d, 0, 12))
        c.doFinal(d, 12, d.size - 12).decodeToString()
    } catch (e: Exception) { default }
}

object Remote : Tunnel {
    private var backend: GoBackend? = null
    override fun getName() = "bth"
    override fun onStateChange(newState: Tunnel.State) {}

    private fun backend(c: Context) = backend ?: GoBackend(c.applicationContext).also { backend = it }

    fun isUp(c: Context) = backend(c).getState(this) == Tunnel.State.UP

    fun set(c: Context, text: String, up: Boolean) {
        // النفق خاص بهذا التطبيق فقط، وباقي الجوال يبقى على اتصاله العادي
        val config = if (up) Config.parse(ByteArrayInputStream(
            text.trim().replaceFirst("[Interface]", "[Interface]\nIncludedApplications = ${c.packageName}").toByteArray()
        )) else null
        backend(c).setState(this, if (up) Tunnel.State.UP else Tunnel.State.DOWN, config)
    }
}

fun writePdf(cards: List<String>, profile: String, out: OutputStream) {
    val doc = PdfDocument()
    val paint = Paint().apply { textAlign = Paint.Align.CENTER; isAntiAlias = true }
    val border = Paint().apply { style = Paint.Style.STROKE }
    cards.chunked(24).forEachIndexed { p, list ->
        val page = doc.startPage(PdfDocument.PageInfo.Builder(595, 842, p + 1).create())
        list.forEachIndexed { i, code ->
            val x = 20f + (i % 3) * 185f
            val y = 20f + (i / 3) * 100f
            page.canvas.drawRect(x, y, x + 180, y + 95, border)
            paint.textSize = 11f
            page.canvas.drawText(profile, x + 90, y + 25, paint)
            paint.textSize = 20f
            page.canvas.drawText(code, x + 90, y + 57, paint)
            paint.textSize = 9f
            page.canvas.drawText("اسم المستخدم = كلمة المرور", x + 90, y + 80, paint)
        }
        doc.finishPage(page)
    }
    doc.writeTo(out)
    doc.close()
}
