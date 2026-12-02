package com.arifzx.posprinter

import android.content.Context

/**
 * Paper roll, described the way standard thermal printer drivers do: the physical
 * roll width plus a non-printable strip on each side.
 *
 * - 58mm roll: 48mm printable = 384 dots at 203 dpi, 5mm margin each side
 * - 80mm roll: 72mm printable = 576 dots at 203 dpi, 4mm margin each side
 *
 * Sizes are in mils (1/1000 inch), the unit Android's print framework uses.
 */
enum class Paper(val label: String, val dots: Int, val widthMils: Int, val marginMils: Int) {
    P58("58mm", 384, 2283, 197),
    P80("80mm", 576, 3150, 157);

    /** Share of the page width lost to each side margin. */
    val marginRatio: Float get() = marginMils.toFloat() / widthMils
}

enum class ConnType(val labelRes: Int) {
    BLUETOOTH(R.string.conn_bluetooth),
    NETWORK(R.string.conn_network),
    USB(R.string.conn_usb),
}

/** Failure with a localized, user-facing message. */
class PrintError(val resId: Int, vararg val args: Any, cause: Throwable? = null) : Exception(cause)

/** Message to show the user, in the current app language. */
fun Throwable.userMessage(context: Context): String =
    if (this is PrintError) context.getString(resId, *args)
    else message ?: context.getString(R.string.msg_failed)

data class PrinterConfig(
    val type: ConnType = ConnType.BLUETOOTH,
    val paper: Paper = Paper.P58,
    val btAddress: String = "",
    val btName: String = "",
    val host: String = "",
    val port: Int = 9100,
    val usbVendorId: Int = 0,
    val usbProductId: Int = 0,
    val usbName: String = "",
    val cut: Boolean = false,
    val feedLines: Int = 3,
) {
    /** Human readable target, or null when nothing is selected yet. */
    val target: String?
        get() = when (type) {
            ConnType.BLUETOOTH -> btAddress.takeIf { it.isNotEmpty() }?.let { btName.ifEmpty { it } }
            ConnType.NETWORK -> host.takeIf { it.isNotBlank() }?.let { "$it:$port" }
            ConnType.USB -> usbName.takeIf { usbVendorId != 0 }
        }

    fun save(context: Context) {
        prefs(context).edit()
            .putString("type", type.name)
            .putString("paper", paper.name)
            .putString("btAddress", btAddress)
            .putString("btName", btName)
            .putString("host", host)
            .putInt("port", port)
            .putInt("usbVendorId", usbVendorId)
            .putInt("usbProductId", usbProductId)
            .putString("usbName", usbName)
            .putBoolean("cut", cut)
            .putInt("feedLines", feedLines)
            .apply()
    }

    companion object {
        private fun prefs(context: Context) =
            context.applicationContext.getSharedPreferences("printer", Context.MODE_PRIVATE)

        fun load(context: Context): PrinterConfig {
            val p = prefs(context)
            val d = PrinterConfig()
            return PrinterConfig(
                type = runCatching { ConnType.valueOf(p.getString("type", null)!!) }.getOrDefault(d.type),
                paper = runCatching { Paper.valueOf(p.getString("paper", null)!!) }.getOrDefault(d.paper),
                btAddress = p.getString("btAddress", "") ?: "",
                btName = p.getString("btName", "") ?: "",
                host = p.getString("host", "") ?: "",
                port = p.getInt("port", d.port),
                usbVendorId = p.getInt("usbVendorId", 0),
                usbProductId = p.getInt("usbProductId", 0),
                usbName = p.getString("usbName", "") ?: "",
                cut = p.getBoolean("cut", d.cut),
                feedLines = p.getInt("feedLines", d.feedLines),
            )
        }
    }
}
