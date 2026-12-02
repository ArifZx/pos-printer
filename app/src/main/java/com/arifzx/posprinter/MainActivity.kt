@file:OptIn(ExperimentalMaterial3Api::class)

package com.arifzx.posprinter

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MODE_TEXT = 0
private const val MODE_PDF = 1
private const val MODE_IMAGE = 2

/** Content handed over by another app via Share / Open with. */
data class Incoming(val mode: Int, val text: String? = null, val uri: Uri? = null)

class MainActivity : ComponentActivity() {
    private var incoming by mutableStateOf<Incoming?>(null)

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(AppLocale.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) incoming = parse(intent)
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                App(incoming) { incoming = null }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        incoming = parse(intent)
    }

    private fun parse(intent: Intent?): Incoming? {
        intent ?: return null
        val uri = when (intent.action) {
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            Intent.ACTION_VIEW -> intent.data
            else -> return null
        }
        val type = intent.type ?: uri?.let { contentResolver.getType(it) } ?: ""
        return when {
            type == "application/pdf" && uri != null -> Incoming(MODE_PDF, uri = uri)
            type.startsWith("image/") && uri != null -> Incoming(MODE_IMAGE, uri = uri)
            uri != null -> Incoming(MODE_TEXT, uri = uri)
            else -> intent.getStringExtra(Intent.EXTRA_TEXT)?.let { Incoming(MODE_TEXT, text = it) }
        }
    }
}

@Composable
private fun App(incoming: Incoming?, onIncomingConsumed: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    var cfg by remember { mutableStateOf(PrinterConfig.load(context)) }
    val setCfg: (PrinterConfig) -> Unit = {
        cfg = it
        it.save(context)
    }

    var tab by rememberSaveable { mutableIntStateOf(if (cfg.target == null) 1 else 0) }
    var mode by rememberSaveable { mutableIntStateOf(MODE_TEXT) }
    var busy by remember { mutableStateOf(false) }

    var text by rememberSaveable { mutableStateOf("") }
    var align by rememberSaveable { mutableIntStateOf(EscPos.ALIGN_LEFT) }
    var bold by rememberSaveable { mutableStateOf(false) }
    var size by rememberSaveable { mutableIntStateOf(0) }
    var asImage by rememberSaveable { mutableStateOf(false) }
    val textOptions = TextOptions(align, bold, size, asImage)

    var pdfUri by rememberSaveable { mutableStateOf<String?>(null) }
    var trimSides by rememberSaveable { mutableStateOf(true) }
    var imageUri by rememberSaveable { mutableStateOf<String?>(null) }
    var dither by rememberSaveable { mutableStateOf(true) }

    LaunchedEffect(incoming) {
        val inc = incoming ?: return@LaunchedEffect
        when (inc.mode) {
            MODE_PDF -> pdfUri = inc.uri.toString()
            MODE_IMAGE -> imageUri = inc.uri.toString()
            else -> text = inc.text ?: withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(inc.uri!!)!!.use { it.readBytes().decodeToString() }
                }.getOrDefault("")
            }
        }
        mode = inc.mode
        tab = 0
        onIncomingConsumed()
    }

    /** Builds the job off the main thread, sends it and reports the outcome. */
    fun print(build: () -> ByteArray) {
        if (busy) return
        if (cfg.target == null) {
            tab = 1
            scope.launch { snackbar.showSnackbar(context.getString(R.string.msg_select_printer)) }
            return
        }
        val current = cfg
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { Printer.send(context, current, build()) }
            }
            busy = false
            snackbar.showSnackbar(
                result.fold({ context.getString(R.string.msg_sent, current.target) }, { it.userMessage(context) })
            )
        }
    }

    // 0 = print screen, 1 = settings screen
    BackHandler(enabled = tab == 1) { tab = 0 }

    Scaffold(
        topBar = {
            if (tab == 0) {
                TopAppBar(
                    title = { Text(stringResource(R.string.app_name)) },
                    actions = {
                        IconButton(onClick = { tab = 1 }) {
                            Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.settings))
                        }
                    },
                )
            } else {
                TopAppBar(
                    title = { Text(stringResource(R.string.settings)) },
                    navigationIcon = {
                        IconButton(onClick = { tab = 0 }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                        }
                    },
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().imePadding()) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (tab == 0) {
                    // Active printer summary; tap to change it in Settings.
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .clickable { tab = 1 }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.status_printer, cfg.target ?: stringResource(R.string.not_set), cfg.paper.label),
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            stringResource(R.string.change),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Choice(
                        listOf(
                            MODE_TEXT to stringResource(R.string.mode_text),
                            MODE_PDF to stringResource(R.string.mode_pdf),
                            MODE_IMAGE to stringResource(R.string.mode_image),
                        ),
                        mode,
                    ) { mode = it }

                    when (mode) {
                        MODE_TEXT -> TextPane(
                            cfg, text, textOptions, busy,
                            onText = { text = it },
                            onOptions = {
                                align = it.align
                                bold = it.bold
                                size = it.size
                                asImage = it.asImage
                            },
                            onPrint = { print { Jobs.text(cfg, text, textOptions) } },
                        )

                        MODE_PDF -> PdfPane(
                            cfg, pdfUri, trimSides, busy,
                            onPick = { pdfUri = it },
                            onTrim = { trimSides = it },
                            onPrint = {
                                val uri = Uri.parse(pdfUri)
                                print {
                                    val file = Render.copyToCache(context, uri)
                                    try {
                                        Jobs.pdf(cfg, file, trimSides)
                                    } finally {
                                        file.delete()
                                    }
                                }
                            },
                        )

                        else -> ImagePane(
                            cfg, imageUri, dither, busy,
                            onPick = { imageUri = it },
                            onDither = { dither = it },
                            onPrint = {
                                val uri = Uri.parse(imageUri)
                                print { Jobs.bitmaps(cfg, listOf(Render.image(context, uri, cfg.paper.dots)), dither) }
                            },
                        )
                    }
                } else {
                    SettingsPane(cfg, setCfg, busy) { print { Jobs.testPage(cfg) } }
                }
            }
        }
    }
}

// --------------------------------------------------------------- Print screen

@Composable
private fun TextPane(
    cfg: PrinterConfig,
    text: String,
    o: TextOptions,
    busy: Boolean,
    onText: (String) -> Unit,
    onOptions: (TextOptions) -> Unit,
    onPrint: () -> Unit,
) {
    OutlinedTextField(
        value = text,
        onValueChange = onText,
        modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp),
        label = { Text(stringResource(R.string.text_label)) },
        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
    )
    Choice(
        listOf(
            EscPos.ALIGN_LEFT to stringResource(R.string.align_left),
            EscPos.ALIGN_CENTER to stringResource(R.string.align_center),
            EscPos.ALIGN_RIGHT to stringResource(R.string.align_right),
        ),
        o.align,
    ) { onOptions(o.copy(align = it)) }
    Choice(
        listOf(
            0 to stringResource(R.string.size_normal),
            1 to stringResource(R.string.size_tall),
            2 to stringResource(R.string.size_large),
        ),
        o.size,
    ) { onOptions(o.copy(size = it)) }
    SwitchRow(stringResource(R.string.bold), o.bold) { onOptions(o.copy(bold = it)) }

    val plain = Jobs.isPlainAscii(text)
    SwitchRow(
        stringResource(R.string.as_image),
        o.asImage || !plain,
        enabled = plain,
        hint = stringResource(if (plain) R.string.as_image_hint_off else R.string.as_image_hint_required),
    ) { onOptions(o.copy(asImage = it)) }

    PrintButton(busy, enabled = text.isNotBlank(), onPrint)

    if (text.isNotBlank()) {
        Preview(listOf(text, o, cfg.paper), note = if (o.asImage || !plain) null else stringResource(R.string.preview_approx)) {
            listOf(Jobs.textBitmap(cfg, text, o))
        }
    }
}

@Composable
private fun PdfPane(
    cfg: PrinterConfig,
    uri: String?,
    trimSides: Boolean,
    busy: Boolean,
    onPick: (String) -> Unit,
    onTrim: (Boolean) -> Unit,
    onPrint: () -> Unit,
) {
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { picked ->
        if (picked != null) onPick(picked.toString())
    }
    OutlinedButton(onClick = { picker.launch(arrayOf("application/pdf")) }) {
        Text(stringResource(if (uri == null) R.string.choose_pdf else R.string.choose_another_pdf))
    }
    SwitchRow(
        stringResource(R.string.crop_margins),
        trimSides,
        hint = stringResource(R.string.crop_margins_hint),
    ) { onTrim(it) }
    PrintButton(busy, enabled = uri != null, onPrint)

    if (uri != null) {
        Preview(listOf(uri, trimSides, cfg.paper), note = stringResource(R.string.preview_pages, PREVIEW_PAGES)) {
            val file = Render.copyToCache(context, Uri.parse(uri))
            try {
                val pages = ArrayList<Bitmap>()
                Render.pdf(file, cfg.paper.dots, trimSides, PREVIEW_PAGES) {
                    pages += EscPos.toMono(it, dither = false).toBitmap()
                }
                pages
            } finally {
                file.delete()
            }
        }
    }
}

@Composable
private fun ImagePane(
    cfg: PrinterConfig,
    uri: String?,
    dither: Boolean,
    busy: Boolean,
    onPick: (String) -> Unit,
    onDither: (Boolean) -> Unit,
    onPrint: () -> Unit,
) {
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { picked ->
        if (picked != null) onPick(picked.toString())
    }
    OutlinedButton(onClick = { picker.launch("image/*") }) {
        Text(stringResource(if (uri == null) R.string.choose_image else R.string.choose_another_image))
    }
    SwitchRow(
        stringResource(R.string.dithering),
        dither,
        hint = stringResource(R.string.dithering_hint),
    ) { onDither(it) }
    PrintButton(busy, enabled = uri != null, onPrint)

    if (uri != null) {
        Preview(listOf(uri, dither, cfg.paper)) {
            listOf(EscPos.toMono(Render.image(context, Uri.parse(uri), cfg.paper.dots), dither).toBitmap())
        }
    }
}

private const val PREVIEW_PAGES = 3

/** Shows exactly the dots that will be printed. [render] runs on a background thread. */
@Composable
private fun Preview(keys: List<Any?>, note: String? = null, render: () -> List<Bitmap>) {
    val context = LocalContext.current
    val state by produceState<Result<List<Bitmap>>?>(null, keys) {
        value = null
        value = withContext(Dispatchers.Default) { runCatching(render) }
    }
    HorizontalDivider()
    Text(
        if (note != null) stringResource(R.string.preview_with_note, note) else stringResource(R.string.preview),
        style = MaterialTheme.typography.labelLarge,
    )
    val result = state
    when {
        result == null -> CircularProgressIndicator()
        result.isFailure -> Text(
            result.exceptionOrNull()?.userMessage(context) ?: stringResource(R.string.preview_failed),
            color = MaterialTheme.colorScheme.error,
        )

        else -> result.getOrThrow().forEach { page ->
            Image(
                bitmap = page.asImageBitmap(),
                contentDescription = stringResource(R.string.preview_description),
                contentScale = ContentScale.FillWidth,
                modifier = Modifier
                    .widthIn(max = 320.dp)
                    .fillMaxWidth()
                    .background(Color.White)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant),
            )
        }
    }
}

// ------------------------------------------------------------ Settings screen

@Composable
private fun SettingsPane(cfg: PrinterConfig, setCfg: (PrinterConfig) -> Unit, busy: Boolean, onTestPrint: () -> Unit) {
    val context = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }

    Section(stringResource(R.string.section_printer))
    Label(stringResource(R.string.paper_width))
    Choice(Paper.entries.map { it to stringResource(R.string.paper_option, it.label, it.dots) }, cfg.paper) { setCfg(cfg.copy(paper = it)) }

    Label(stringResource(R.string.connection))
    Choice(ConnType.entries.map { it to stringResource(it.labelRes) }, cfg.type) { setCfg(cfg.copy(type = it)) }

    when (cfg.type) {
        ConnType.BLUETOOTH -> {
            val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh++ }
            val granted = remember(refresh) { Printer.hasBluetoothPermission(context) }
            val devices = remember(refresh) { Printer.pairedDevices(context) }
            when {
                !granted -> {
                    Text(stringResource(R.string.bt_permission_needed))
                    Button(onClick = {
                        if (Build.VERSION.SDK_INT >= 31) permission.launch(Manifest.permission.BLUETOOTH_CONNECT)
                    }) { Text(stringResource(R.string.bt_grant)) }
                }

                !Printer.isBluetoothOn(context) -> Text(stringResource(R.string.bt_off))
                devices.isEmpty() -> Text(stringResource(R.string.bt_no_paired))
                else -> devices.forEach { (name, address) ->
                    DeviceRow(name, address, selected = address == cfg.btAddress) {
                        setCfg(cfg.copy(btAddress = address, btName = name))
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { refresh++ }) { Text(stringResource(R.string.refresh)) }
                TextButton(onClick = { context.open(Settings.ACTION_BLUETOOTH_SETTINGS) }) { Text(stringResource(R.string.bt_settings)) }
            }
        }

        ConnType.NETWORK -> {
            var port by remember { mutableStateOf(cfg.port.toString()) }
            OutlinedTextField(
                value = cfg.host,
                onValueChange = { setCfg(cfg.copy(host = it.trim())) },
                label = { Text(stringResource(R.string.net_ip)) },
                placeholder = { Text("192.168.1.100") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = port,
                onValueChange = { v ->
                    port = v.filter(Char::isDigit).take(5)
                    port.toIntOrNull()?.takeIf { it in 1..65535 }?.let { setCfg(cfg.copy(port = it)) }
                },
                label = { Text(stringResource(R.string.net_port)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.width(200.dp),
            )
        }

        ConnType.USB -> {
            val devices = remember(refresh) { Printer.usbDevices(context) }
            if (devices.isEmpty()) Text(stringResource(R.string.usb_none))
            devices.forEach { d ->
                val selected = d.vendorId == cfg.usbVendorId && d.productId == cfg.usbProductId
                val allowed = remember(refresh) { Printer.hasUsbPermission(context, d) }
                DeviceRow(Printer.usbLabel(d), stringResource(if (allowed) R.string.usb_granted else R.string.usb_tap_to_grant), selected) {
                    setCfg(cfg.copy(usbVendorId = d.vendorId, usbProductId = d.productId, usbName = Printer.usbLabel(d)))
                    if (!Printer.hasUsbPermission(context, d)) Printer.requestUsbPermission(context, d)
                    refresh++
                }
            }
            OutlinedButton(onClick = { refresh++ }) { Text(stringResource(R.string.refresh)) }
        }
    }

    Label(stringResource(R.string.after_printing))
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.feed_lines), Modifier.weight(1f))
        OutlinedButton(onClick = { setCfg(cfg.copy(feedLines = (cfg.feedLines - 1).coerceAtLeast(0))) }) { Text("-") }
        Text(cfg.feedLines.toString())
        OutlinedButton(onClick = { setCfg(cfg.copy(feedLines = (cfg.feedLines + 1).coerceAtMost(10))) }) { Text("+") }
    }
    SwitchRow(stringResource(R.string.cut_paper), cfg.cut, hint = stringResource(R.string.cut_paper_hint)) { setCfg(cfg.copy(cut = it)) }

    Button(onClick = onTestPrint, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(if (busy) R.string.printing else R.string.test_print))
    }

    HorizontalDivider()
    Section(stringResource(R.string.language))
    val current = AppLocale.get(context)
    Choice(listOf("" to stringResource(R.string.language_system)) + AppLocale.LANGUAGES, current) { tag ->
        (context as? Activity)?.let { AppLocale.set(it, tag) }
    }

    HorizontalDivider()
    Section(stringResource(R.string.other_apps_title))
    Text(
        stringResource(R.string.other_apps_body),
        style = MaterialTheme.typography.bodyMedium,
    )
    OutlinedButton(onClick = { context.open(Settings.ACTION_PRINT_SETTINGS) }) { Text(stringResource(R.string.open_print_settings)) }
}

// --------------------------------------------------------------- Small pieces

@Composable
private fun Section(text: String) =
    Text(text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)

@Composable
private fun Label(text: String) = Text(text, style = MaterialTheme.typography.titleSmall)

@Composable
private fun <T> Choice(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        options.forEach { (value, label) ->
            FilterChip(selected = value == selected, onClick = { onSelect(value) }, label = { Text(label) })
        }
    }
}

@Composable
private fun SwitchRow(
    label: String,
    checked: Boolean,
    enabled: Boolean = true,
    hint: String? = null,
    onChange: (Boolean) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label)
            if (hint != null) {
                Text(
                    hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun DeviceRow(title: String, subtitle: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column {
            Text(title)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PrintButton(busy: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled && !busy, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(if (busy) R.string.printing else R.string.print))
    }
}

private fun Context.open(action: String) {
    runCatching { startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}
