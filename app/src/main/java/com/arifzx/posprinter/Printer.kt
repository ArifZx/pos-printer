package com.arifzx.posprinter

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID

/** Sends raw bytes to the configured printer. Blocking - call off the main thread. */
object Printer {
    private val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    private val lock = Any()

    /** One job at a time: a second connection to the same printer would fail. */
    fun send(context: Context, cfg: PrinterConfig, data: ByteArray) = synchronized(lock) {
        when (cfg.type) {
            ConnType.BLUETOOTH -> sendBluetooth(context, cfg, data)
            ConnType.NETWORK -> sendNetwork(cfg, data)
            ConnType.USB -> sendUsb(context, cfg, data)
        }
    }

    // ---------------------------------------------------------------- Bluetooth

    fun hasBluetoothPermission(context: Context) =
        Build.VERSION.SDK_INT < 31 ||
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun adapter(context: Context): BluetoothAdapter? =
        context.getSystemService(BluetoothManager::class.java)?.adapter

    fun isBluetoothOn(context: Context) = adapter(context)?.isEnabled == true

    /** Paired devices as (name, MAC). Empty when permission is missing or Bluetooth is off. */
    @SuppressLint("MissingPermission")
    fun pairedDevices(context: Context): List<Pair<String, String>> {
        if (!hasBluetoothPermission(context)) return emptyList()
        return try {
            adapter(context)?.bondedDevices.orEmpty()
                .map { (it.name ?: it.address) to it.address }
                .sortedBy { it.first.lowercase() }
        } catch (e: SecurityException) {
            emptyList()
        }
    }

    @SuppressLint("MissingPermission")
    private fun sendBluetooth(context: Context, cfg: PrinterConfig, data: ByteArray) {
        if (cfg.btAddress.isEmpty()) throw PrintError(R.string.err_no_bt_selected)
        if (!hasBluetoothPermission(context)) throw PrintError(R.string.err_bt_permission)
        val adapter = adapter(context) ?: throw PrintError(R.string.err_no_bt)
        if (!adapter.isEnabled) throw PrintError(R.string.err_bt_off)
        val device = adapter.getRemoteDevice(cfg.btAddress)
        val socket = connect(device)
        try {
            val out = socket.outputStream
            // Cheap printers have small receive buffers and unreliable flow control:
            // write small chunks with a short pause so raster data is not dropped.
            var off = 0
            while (off < data.size) {
                val n = minOf(BT_CHUNK, data.size - off)
                out.write(data, off, n)
                out.flush()
                off += n
                if (off < data.size) Thread.sleep(BT_CHUNK_PAUSE_MS)
            }
            // Closing an RFCOMM socket discards bytes still queued in the stack.
            Thread.sleep(BT_DRAIN_MS)
        } catch (e: IOException) {
            throw PrintError(R.string.err_bt_lost, cause = e)
        } finally {
            runCatching { socket.close() }
        }
    }

    /** Printers differ in which RFCOMM flavour they accept, so try them in turn. */
    @SuppressLint("MissingPermission")
    private fun connect(device: BluetoothDevice): BluetoothSocket {
        val attempts = listOf<() -> BluetoothSocket>(
            { device.createRfcommSocketToServiceRecord(SPP) },
            { device.createInsecureRfcommSocketToServiceRecord(SPP) },
            {
                // Last resort for printers with a broken SDP record: fixed channel 1.
                device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
                    .invoke(device, 1) as BluetoothSocket
            },
        )
        var last: Exception? = null
        for (create in attempts) {
            var socket: BluetoothSocket? = null
            try {
                socket = create()
                socket.connect()
                return socket
            } catch (e: Exception) {
                last = e
                runCatching { socket?.close() }
                Thread.sleep(300)
            }
        }
        throw PrintError(R.string.err_bt_connect, cause = last)
    }

    private const val BT_CHUNK = 1024
    private const val BT_CHUNK_PAUSE_MS = 12L
    private const val BT_DRAIN_MS = 800L

    // ------------------------------------------------------------------ Network

    private fun sendNetwork(cfg: PrinterConfig, data: ByteArray) {
        if (cfg.host.isBlank()) throw PrintError(R.string.err_no_ip)
        Socket().use { socket ->
            try {
                socket.connect(InetSocketAddress(cfg.host.trim(), cfg.port), 5000)
            } catch (e: IOException) {
                throw PrintError(R.string.err_net_connect, cfg.host, cfg.port, cause = e)
            }
            socket.getOutputStream().apply {
                write(data)
                flush()
            }
        }
    }

    // ---------------------------------------------------------------------- USB

    private const val ACTION_USB_PERMISSION = "com.arifzx.posprinter.USB_PERMISSION"

    private fun usb(context: Context) = context.getSystemService(UsbManager::class.java)

    /** Attached devices that expose a bulk OUT endpoint (i.e. can receive print data). */
    fun usbDevices(context: Context): List<UsbDevice> =
        usb(context)?.deviceList?.values.orEmpty().filter { findOut(it) != null }

    fun usbLabel(d: UsbDevice): String =
        (d.productName ?: "USB") + " (%04x:%04x)".format(d.vendorId, d.productId)

    fun hasUsbPermission(context: Context, d: UsbDevice) = usb(context)?.hasPermission(d) == true

    /** Shows the system USB permission dialog. */
    fun requestUsbPermission(context: Context, d: UsbDevice) {
        val intent = Intent(ACTION_USB_PERMISSION).setPackage(context.packageName)
        val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        usb(context)?.requestPermission(d, PendingIntent.getBroadcast(context, 0, intent, flags))
    }

    private fun findOut(d: UsbDevice): Pair<UsbInterface, UsbEndpoint>? {
        var fallback: Pair<UsbInterface, UsbEndpoint>? = null
        for (i in 0 until d.interfaceCount) {
            val intf = d.getInterface(i)
            for (e in 0 until intf.endpointCount) {
                val ep = intf.getEndpoint(e)
                if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK && ep.direction == UsbConstants.USB_DIR_OUT) {
                    if (intf.interfaceClass == UsbConstants.USB_CLASS_PRINTER) return intf to ep
                    if (fallback == null) fallback = intf to ep
                }
            }
        }
        return fallback
    }

    private fun sendUsb(context: Context, cfg: PrinterConfig, data: ByteArray) {
        if (cfg.usbVendorId == 0) throw PrintError(R.string.err_no_usb_selected)
        val manager = usb(context) ?: throw PrintError(R.string.err_no_usb_host)
        val device = manager.deviceList.values
            .firstOrNull { it.vendorId == cfg.usbVendorId && it.productId == cfg.usbProductId }
            ?: throw PrintError(R.string.err_usb_not_connected)
        if (!manager.hasPermission(device)) throw PrintError(R.string.err_usb_permission)
        val (intf, ep) = findOut(device) ?: throw PrintError(R.string.err_usb_not_printer)
        val conn = manager.openDevice(device) ?: throw PrintError(R.string.err_usb_open)
        try {
            if (!conn.claimInterface(intf, true)) throw PrintError(R.string.err_usb_open)
            var off = 0
            while (off < data.size) {
                val n = conn.bulkTransfer(ep, data, off, minOf(4096, data.size - off), 10_000)
                if (n < 0) throw PrintError(R.string.err_usb_transfer)
                off += n
            }
            conn.releaseInterface(intf)
        } finally {
            conn.close()
        }
    }
}
