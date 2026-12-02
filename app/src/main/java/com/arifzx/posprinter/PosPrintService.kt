package com.arifzx.posprinter

import android.content.Context
import android.os.Handler
import android.util.Log
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.print.PrintAttributes
import android.print.PrinterCapabilitiesInfo
import android.print.PrinterId
import android.print.PrinterInfo
import android.printservice.PrintJob
import android.printservice.PrintService
import android.printservice.PrinterDiscoverySession
import java.io.File
import java.util.concurrent.Executors

/**
 * System print driver. Once enabled in Settings > Printing, the configured
 * POS printer appears in the Android print dialog of every app. The framework
 * hands over a PDF, which is rasterized and sent as ESC/POS.
 */
class PosPrintService : PrintService() {

    /** Context whose resources follow the in-app language choice. */
    private val localized: Context get() = AppLocale.wrap(this)

    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    override fun onCreatePrinterDiscoverySession(): PrinterDiscoverySession =
        object : PrinterDiscoverySession() {
            // Publish the printer once per session, with full capabilities. Every
            // addPrinters() call updates the printer and makes the print dialog lay the
            // document out again. Chrome fails a layout that arrives while it is still
            // writing the previous preview PDF (PrintSession.onLayout), which shows
            // "There was a problem printing the page". So state tracking must not
            // re-publish an unchanged printer.
            private var published = false

            private val sid = Integer.toHexString(System.identityHashCode(this))

            init {
                Log.d(TAG, "session $sid created")
            }

            override fun onStartPrinterDiscovery(priorityList: List<PrinterId>) {
                Log.d(TAG, "session $sid startDiscovery")
                publish()
            }

            override fun onStartPrinterStateTracking(printerId: PrinterId) {
                Log.d(TAG, "session $sid startTracking")
                publish()
            }

            override fun onStopPrinterDiscovery() = Log.d(TAG, "session $sid stopDiscovery").let {}
            override fun onValidatePrinters(printerIds: List<PrinterId>) = Log.d(TAG, "session $sid validate").let {}
            override fun onStopPrinterStateTracking(printerId: PrinterId) = Log.d(TAG, "session $sid stopTracking").let {}
            override fun onDestroy() = Log.d(TAG, "session $sid destroyed").let {}

            private fun publish() {
                if (published) {
                    Log.d(TAG, "session $sid publish skipped")
                    return
                }
                addPrinters(listOf(buildPrinter()))
                published = true
                Log.d(TAG, "session $sid published")
            }
        }

    private fun buildPrinter(): PrinterInfo {
        val cfg = PrinterConfig.load(this)
        val id = generatePrinterId(PRINTER_LOCAL_ID)
        val target = cfg.target
        val status = if (target == null) PrinterInfo.STATUS_UNAVAILABLE else PrinterInfo.STATUS_IDLE
        val info = PrinterInfo.Builder(id, localized.getString(R.string.svc_printer_name), status)
            .setDescription(target ?: localized.getString(R.string.svc_not_configured))
        val caps = PrinterCapabilitiesInfo.Builder(id)
        // One media size: the roll chosen in Settings, as physical roll width x 297mm
        // (the usual roll page length in drivers). Roll paper has no fixed length;
        // blank space below the content is trimmed when printing. The unprintable
        // side strips are reported as min margins.
        val paper = cfg.paper
        caps.addMediaSize(
            PrintAttributes.MediaSize(paper.name, paper.label, paper.widthMils, PAGE_LENGTH_MILS),
            true,
        )
        caps.addResolution(PrintAttributes.Resolution("r203", "203 dpi", 203, 203), true)
        caps.setColorModes(PrintAttributes.COLOR_MODE_MONOCHROME, PrintAttributes.COLOR_MODE_MONOCHROME)
        caps.setMinMargins(PrintAttributes.Margins(paper.marginMils, 0, paper.marginMils, 0))

        return info.setCapabilities(caps.build()).build()
    }

    override fun onPrintJobQueued(printJob: PrintJob) {
        val cfg = PrinterConfig.load(this)
        val info = printJob.info
        val pfd = printJob.document.data
        if (pfd == null) {
            printJob.fail(localized.getString(R.string.err_no_data))
            return
        }
        // Paper is taken from the media size picked in the print dialog.
        val paper = info.attributes.mediaSize?.id
            ?.let { id -> Paper.entries.firstOrNull { it.name == id } }
            ?: cfg.paper
        val copies = info.copies.coerceAtLeast(1)
        printJob.start()

        worker.execute {
            val result = runCatching {
                val file = File.createTempFile("job", ".pdf", cacheDir)
                try {
                    ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
                        file.outputStream().use { input.copyTo(it) }
                    }
                    val data = Jobs.pdf(cfg.copy(paper = paper), file, trimSides = false, physicalPage = true)
                    repeat(copies) {
                        if (!printJob.isCancelled) Printer.send(this, cfg, data)
                    }
                } finally {
                    file.delete()
                }
            }
            main.post {
                runCatching {
                    when {
                        printJob.isCancelled -> Unit
                        result.isSuccess -> printJob.complete()
                        else -> printJob.fail(result.exceptionOrNull()?.userMessage(localized) ?: localized.getString(R.string.msg_failed))
                    }
                }
            }
        }
    }

    override fun onRequestCancelPrintJob(printJob: PrintJob) {
        printJob.cancel()
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }

    private companion object {
        const val TAG = "PosPrintService"
        const val PRINTER_LOCAL_ID = "pos"
        /** 297mm page length in mils (1/1000 inch), the usual roll page length in drivers. */
        const val PAGE_LENGTH_MILS = 11693
    }
}
