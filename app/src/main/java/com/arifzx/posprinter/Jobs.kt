package com.arifzx.posprinter

import android.graphics.Bitmap
import java.io.ByteArrayOutputStream
import java.io.File

data class TextOptions(
    val align: Int = EscPos.ALIGN_LEFT,
    val bold: Boolean = false,
    /** 0 = normal, 1 = double height, 2 = double width + height */
    val size: Int = 0,
    /** Force rendering as bitmap (needed for non-ASCII scripts and emoji). */
    val asImage: Boolean = false,
)

/** Builds complete ESC/POS byte streams ready to send to the printer. */
object Jobs {

    /** True when the printer's built-in font can print [text] as-is. */
    fun isPlainAscii(text: String) = text.all { it == '\n' || it == '\r' || it == '\t' || it.code in 32..126 }

    fun text(cfg: PrinterConfig, text: String, o: TextOptions): ByteArray {
        if (o.asImage || !isPlainAscii(text)) {
            return bitmaps(cfg, listOf(textBitmap(cfg, text, o)), dither = false)
        }
        val out = ByteArrayOutputStream()
        out.write(EscPos.INIT)
        out.write(EscPos.align(o.align))
        out.write(EscPos.bold(o.bold))
        out.write(EscPos.size(if (o.size == 2) 2 else 1, if (o.size >= 1) 2 else 1))
        val clean = text.replace("\r\n", "\n").replace('\r', '\n').replace("\t", "    ")
        out.write(clean.toByteArray(Charsets.US_ASCII))
        out.write('\n'.code)
        out.write(EscPos.size(1, 1))
        out.write(EscPos.bold(false))
        out.write(EscPos.align(EscPos.ALIGN_LEFT))
        tail(cfg, out)
        return out.toByteArray()
    }

    /** Bitmap mirroring the printer font metrics: 12-dot wide cells (32 / 48 columns). */
    fun textBitmap(cfg: PrinterConfig, text: String, o: TextOptions): Bitmap = when (o.size) {
        1 -> Render.text(text, cfg.paper.dots, 40f, 0.5f, o.bold, o.align)
        2 -> Render.text(text, cfg.paper.dots, 40f, 1f, o.bold, o.align)
        else -> Render.text(text, cfg.paper.dots, 20f, 1f, o.bold, o.align)
    }

    fun bitmaps(cfg: PrinterConfig, pages: List<Bitmap>, dither: Boolean): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(EscPos.INIT)
        for (page in pages) out.write(EscPos.raster(EscPos.toMono(page, dither)))
        tail(cfg, out)
        return out.toByteArray()
    }

    /** [physicalPage]: the PDF page is the full roll width including the unprintable margins. */
    fun pdf(cfg: PrinterConfig, file: File, trimSides: Boolean, physicalPage: Boolean = false): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(EscPos.INIT)
        var pages = 0
        val margin = if (physicalPage) cfg.paper.marginRatio else 0f
        Render.pdf(file, cfg.paper.dots, trimSides, sideMargin = margin) { page ->
            if (pages > 0) out.write(EscPos.feed(1))
            out.write(EscPos.raster(EscPos.toMono(page, dither = false)))
            page.recycle()
            pages++
        }
        if (pages == 0) throw PrintError(R.string.err_pdf_empty)
        tail(cfg, out)
        return out.toByteArray()
    }

    fun testPage(cfg: PrinterConfig): ByteArray {
        val cols = cfg.paper.dots / 12
        val out = ByteArrayOutputStream()
        out.write(EscPos.INIT)
        out.write(EscPos.align(EscPos.ALIGN_CENTER))
        out.write(EscPos.size(2, 2))
        out.write("TEST PRINT\n".toByteArray(Charsets.US_ASCII))
        out.write(EscPos.size(1, 1))
        out.write("${cfg.paper.label} / ${cfg.paper.dots} dots / $cols cols\n".toByteArray(Charsets.US_ASCII))
        out.write(EscPos.align(EscPos.ALIGN_LEFT))
        out.write(("-".repeat(cols) + "\n").toByteArray(Charsets.US_ASCII))
        out.write(("1234567890".repeat(cols / 10 + 1).take(cols) + "\n").toByteArray(Charsets.US_ASCII))
        out.write(("-".repeat(cols) + "\n").toByteArray(Charsets.US_ASCII))
        // Raster check: the frame must touch both paper edges without wrapping.
        val w = cfg.paper.dots
        val rb = w / 8
        val h = 48
        val bits = ByteArray(rb * h)
        for (y in 0 until h) for (x in 0 until w) {
            val on = y < 2 || y >= h - 2 || x < 2 || x >= w - 2 || (x + y) % 16 == 0
            if (on) bits[y * rb + (x shr 3)] = (bits[y * rb + (x shr 3)].toInt() or (0x80 shr (x and 7))).toByte()
        }
        out.write(EscPos.raster(Mono(w, h, bits)))
        tail(cfg, out)
        return out.toByteArray()
    }

    private fun tail(cfg: PrinterConfig, out: ByteArrayOutputStream) {
        if (cfg.feedLines > 0) {
            // ESC d + ESC J for printers that ignore one; raw LF for printers that ignore both
            out.write(EscPos.feed(cfg.feedLines))
            out.write(EscPos.feedDots((cfg.feedLines * 24).coerceAtMost(255)))
            repeat(cfg.feedLines) { out.write(0x0A) }
        }
        if (cfg.cut) out.write(EscPos.CUT)
    }
}
