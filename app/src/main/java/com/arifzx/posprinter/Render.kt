package com.arifzx.posprinter

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Typeface
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import java.io.File

/** Turns text / images / PDF pages into bitmaps exactly [Paper.dots] wide. */
object Render {

    fun text(text: String, dots: Int, textSizePx: Float, scaleX: Float, bold: Boolean, align: Int): Bitmap {
        val paint = TextPaint().apply {
            isAntiAlias = false
            color = Color.BLACK
            textSize = textSizePx
            textScaleX = scaleX
            typeface = Typeface.create(Typeface.MONOSPACE, if (bold) Typeface.BOLD else Typeface.NORMAL)
        }
        val alignment = when (align) {
            EscPos.ALIGN_CENTER -> Layout.Alignment.ALIGN_CENTER
            EscPos.ALIGN_RIGHT -> Layout.Alignment.ALIGN_OPPOSITE
            else -> Layout.Alignment.ALIGN_NORMAL
        }
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, dots)
            .setAlignment(alignment)
            .build()
        val bmp = Bitmap.createBitmap(dots, layout.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        layout.draw(Canvas(bmp))
        return bmp
    }

    fun image(context: Context, uri: Uri, dots: Int): Bitmap {
        val src = if (Build.VERSION.SDK_INT >= 28) {
            // ImageDecoder applies EXIF rotation and downsamples while decoding.
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val w = info.size.width
                if (w > dots) decoder.setTargetSize(dots, (info.size.height.toLong() * dots / w).toInt().coerceAtLeast(1))
            }
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= dots) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            context.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, opts) }
                ?: throw PrintError(R.string.err_image_decode)
        }
        return fitWidth(src, dots)
    }

    /** Copies [uri] into a seekable cache file (PdfRenderer cannot read pipes). */
    fun copyToCache(context: Context, uri: Uri): File {
        val file = File.createTempFile("doc", ".pdf", context.cacheDir)
        val input = context.contentResolver.openInputStream(uri) ?: throw PrintError(R.string.err_file_open)
        input.use { i -> file.outputStream().use { i.copyTo(it) } }
        return file
    }

    /**
     * Renders each page of [file] at printer width and passes it to [onPage].
     * Blank areas above/below content are dropped (roll paper has no page height).
     * [sideMargin] is the share of the page width on each side that the printer
     * cannot print (from the paper's min margins); it is cut off so the printable
     * area maps 1:1 onto printer dots.
     * [trimSides] also crops left/right whitespace and re-scales, so an A4
     * document fills the narrow roll instead of becoming unreadably small.
     */
    fun pdf(
        file: File,
        dots: Int,
        trimSides: Boolean,
        maxPages: Int = Int.MAX_VALUE,
        sideMargin: Float = 0f,
        onPage: (Bitmap) -> Unit,
    ) {
        val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        val renderer = try {
            PdfRenderer(pfd)
        } catch (e: SecurityException) {
            pfd.close()
            throw PrintError(R.string.err_pdf_password, cause = e)
        } catch (e: Exception) {
            pfd.close()
            throw PrintError(R.string.err_pdf_read, cause = e)
        }
        renderer.use {
            for (i in 0 until minOf(renderer.pageCount, maxPages)) {
                renderer.openPage(i).use { page ->
                    // Width the printable area should have; oversize when trimming so the
                    // crop still has detail after re-scale.
                    var target = if (trimSides) dots * 2 else dots
                    var w = (target / (1f - 2f * sideMargin)).toInt()
                    var h = (page.height.toLong() * w / page.width).toInt().coerceAtLeast(1)
                    if (w.toLong() * h > 24_000_000L) {
                        target = dots
                        w = (target / (1f - 2f * sideMargin)).toInt()
                        h = (page.height.toLong() * w / page.width).toInt().coerceAtLeast(1)
                    }
                    val full = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    full.eraseColor(Color.WHITE)
                    page.render(full, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                    // Drop the unprintable side strips only when they are blank. Some apps
                    // ignore min margins and draw to the edge; then the whole page is scaled
                    // down instead, so nothing is cut off.
                    val left = ((w - target) / 2).coerceAtLeast(0)
                    val bmp = if (left > 0 && isBlank(full, 0, left) && isBlank(full, w - left, w)) {
                        Bitmap.createBitmap(full, left, 0, w - 2 * left, h)
                    } else {
                        full
                    }
                    val trimmed = trimWhite(bmp, trimSides)
                    if (trimmed != null) onPage(fitWidth(trimmed, dots))
                }
            }
        }
    }

    fun pdfPageCount(file: File): Int =
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { it.pageCount }
        }

    private fun fitWidth(src: Bitmap, dots: Int): Bitmap {
        if (src.width == dots) return src
        val h = (src.height.toLong() * dots / src.width).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, dots, h, true)
    }

    /** True when columns [fromX, toX) of [bmp] contain no ink. */
    private fun isBlank(bmp: Bitmap, fromX: Int, toX: Int): Boolean {
        val w = toX - fromX
        if (w <= 0) return true
        val row = IntArray(w)
        for (y in 0 until bmp.height) {
            bmp.getPixels(row, 0, w, fromX, y, w, 1)
            for (c in row) if (isInk(c)) return false
        }
        return true
    }

    private fun isInk(c: Int) =
        Color.alpha(c) > 32 && (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) < 240_000

    /** Crops to the ink bounding box; null when the bitmap is entirely blank. */
    private fun trimWhite(src: Bitmap, sides: Boolean): Bitmap? {
        val w = src.width
        val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        var top = -1
        var bottom = -1
        var left = w
        var right = -1
        for (y in 0 until h) {
            val o = y * w
            for (x in 0 until w) {
                val c = px[o + x]
                if (isInk(c)) {
                    if (top < 0) top = y
                    bottom = y
                    if (x < left) left = x
                    if (x > right) right = x
                }
            }
        }
        if (top < 0) return null
        if (!sides) {
            left = 0
            right = w - 1
        }
        return Bitmap.createBitmap(src, left, top, right - left + 1, bottom - top + 1)
    }
}
