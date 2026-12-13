package com.arifzx.posprinter

import android.graphics.Bitmap
import android.graphics.Color
import java.io.ByteArrayOutputStream

/** 1-bit image, rows packed MSB first, 1 = black dot. */
class Mono(val width: Int, val height: Int, val bits: ByteArray) {
    val rowBytes: Int get() = (width + 7) / 8

    fun toBitmap(): Bitmap {
        val px = IntArray(width * height)
        for (y in 0 until height) {
            val row = y * rowBytes
            for (x in 0 until width) {
                val black = (bits[row + (x shr 3)].toInt() shr (7 - (x and 7))) and 1 == 1
                px[y * width + x] = if (black) Color.BLACK else Color.WHITE
            }
        }
        return Bitmap.createBitmap(px, width, height, Bitmap.Config.ARGB_8888)
    }
}

/** ESC/POS command encoder. */
object EscPos {
    const val ALIGN_LEFT = 0
    const val ALIGN_CENTER = 1
    const val ALIGN_RIGHT = 2

    /** Rows per GS v 0 command. Small bands keep cheap printers' buffers happy. */
    private const val BAND_ROWS = 128

    val INIT = byteArrayOf(0x1B, 0x40)
    val CUT = byteArrayOf(0x1D, 0x56, 0x42, 0x00)

    fun align(a: Int) = byteArrayOf(0x1B, 0x61, a.toByte())
    fun bold(on: Boolean) = byteArrayOf(0x1B, 0x45, if (on) 1 else 0)

    /** Character magnification, each 1..8. */
    fun size(w: Int, h: Int) = byteArrayOf(0x1D, 0x21, (((w - 1) shl 4) or (h - 1)).toByte())
    fun feed(lines: Int) = byteArrayOf(0x1B, 0x64, lines.coerceIn(0, 255).toByte())

    /** Feed paper by dots (1 dot ≈ 0.125 mm at 203 dpi). More reliable on cheap printers. */
    fun feedDots(dots: Int) = byteArrayOf(0x1B, 0x4A, dots.coerceIn(0, 255).toByte())

    /**
     * Converts to 1-bit. [dither] = Floyd-Steinberg (photos); otherwise plain
     * threshold (text, PDF, line art - keeps edges crisp).
     */
    fun toMono(bmp: Bitmap, dither: Boolean): Mono {
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val gray = FloatArray(w * h)
        for (i in px.indices) {
            val c = px[i]
            val lum = 0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)
            // composite over white paper
            gray[i] = 255f - (Color.alpha(c) / 255f) * (255f - lum)
        }
        val rowBytes = (w + 7) / 8
        val bits = ByteArray(rowBytes * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = y * w + x
                val old = gray[i]
                val black = old < 128f
                if (black) {
                    val b = y * rowBytes + (x shr 3)
                    bits[b] = (bits[b].toInt() or (0x80 shr (x and 7))).toByte()
                }
                if (dither) {
                    val err = old - if (black) 0f else 255f
                    if (x + 1 < w) gray[i + 1] += err * 7f / 16f
                    if (y + 1 < h) {
                        if (x > 0) gray[i + w - 1] += err * 3f / 16f
                        gray[i + w] += err * 5f / 16f
                        if (x + 1 < w) gray[i + w + 1] += err * 1f / 16f
                    }
                }
            }
        }
        return Mono(w, h, bits)
    }

    /** Raster bit image (GS v 0), split into bands. */
    fun raster(mono: Mono): ByteArray {
        val out = ByteArrayOutputStream(mono.bits.size + 64)
        val rb = mono.rowBytes
        var y = 0
        while (y < mono.height) {
            val rows = minOf(BAND_ROWS, mono.height - y)
            out.write(byteArrayOf(0x1D, 0x76, 0x30, 0x00, rb.toByte(), (rb shr 8).toByte(), rows.toByte(), (rows shr 8).toByte()))
            out.write(mono.bits, y * rb, rows * rb)
            y += rows
        }
        return out.toByteArray()
    }
}
