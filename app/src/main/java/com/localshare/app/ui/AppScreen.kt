package com.localshare.app.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localshare.app.ShareMode
import com.localshare.app.ShareStatus
import com.localshare.app.ShareViewModel
import com.localshare.app.data.IncomingFile
import com.localshare.app.data.OutgoingFile

@Composable
fun AppScreen(vm: ShareViewModel) {
    val context = LocalContext.current
    val status by vm.status.collectAsStateWithLifecycle()
    val outgoing by vm.store.outgoing.collectAsStateWithLifecycle()
    val incoming by vm.store.incoming.collectAsStateWithLifecycle()

    // --- permission for the local-only hotspot ---
    val hotspotPermission =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES
        else Manifest.permission.ACCESS_FINE_LOCATION
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) vm.start(ShareMode.HOTSPOT)
        else vm.showError("Permission is needed to create the phone hotspot. You can still use \"Same Wi-Fi\".")
    }
    val startHotspot = {
        if (ContextCompat.checkSelfPermission(context, hotspotPermission) == PackageManager.PERMISSION_GRANTED) {
            vm.start(ShareMode.HOTSPOT)
        } else {
            permissionLauncher.launch(hotspotPermission)
        }
    }

    // --- pickers for files to send ---
    val photoPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia()
    ) { uris -> vm.store.addOutgoing(uris) }

    val docPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        uris.forEach { uri ->
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        vm.store.addOutgoing(uris)
    }

    Scaffold { padding ->
        LazyColumn(
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp,
                top = padding.calculateTopPadding() + 16.dp,
                bottom = padding.calculateBottomPadding() + 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Column {
                    Text("LocalShare", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                    Text(
                        "Share with iPhone, iPad and Mac. Works offline, nothing to install on the other device.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            item {
                ConnectionCard(
                    status = status,
                    onStartHotspot = startHotspot,
                    onStartWifi = { vm.start(ShareMode.WIFI) },
                    onStop = vm::stop,
                )
            }

            // ----- Android -> iPhone -----
            item {
                Column {
                    SectionHeader("Send to iPhone / Mac (${outgoing.size})") {
                        if (outgoing.isNotEmpty()) TextButton(onClick = vm.store::clearOutgoing) { Text("Clear") }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                        }) { Text("Add photos") }
                        OutlinedButton(onClick = { docPicker.launch(arrayOf("*/*")) }) { Text("Add files") }
                    }
                    if (outgoing.isEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "Tip: you can also use Share → LocalShare from your Gallery or Files app.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            items(outgoing, key = { "out-" + it.id }) { file ->
                OutgoingRow(file, context) { vm.store.removeOutgoing(file.id) }
            }

            // ----- iPhone -> Android -----
            item {
                Column {
                    HorizontalDivider()
                    SectionHeader("Received (${incoming.size})") {
                        if (incoming.any { it.done || it.failed }) {
                            TextButton(onClick = vm.store::clearFinishedIncoming) { Text("Clear list") }
                        }
                    }
                    if (incoming.isEmpty()) {
                        Text(
                            "Files sent from the iPhone appear here. Saved to Pictures, Movies or Download › LocalShare.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            items(incoming.asReversed(), key = { "in-" + it.id }) { file ->
                IncomingRow(file, context)
            }
        }
    }
}

@Composable
private fun ConnectionCard(
    status: ShareStatus,
    onStartHotspot: () -> Unit,
    onStartWifi: () -> Unit,
    onStop: () -> Unit,
) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            when (status) {
                ShareStatus.Idle, is ShareStatus.Error -> {
                    if (status is ShareStatus.Error) {
                        Text(status.message, color = MaterialTheme.colorScheme.error)
                    }
                    Text("How should the other device connect?", fontWeight = FontWeight.SemiBold)
                    Button(onClick = onStartHotspot, modifier = Modifier.fillMaxWidth()) {
                        Text("Phone hotspot (no Wi-Fi or internet needed)")
                    }
                    OutlinedButton(onClick = onStartWifi, modifier = Modifier.fillMaxWidth()) {
                        Text("Same Wi-Fi network")
                    }
                    Text(
                        "Both options are offline: files go directly between the two devices and use no mobile data.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                ShareStatus.Starting -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(24.dp))
                    Spacer(Modifier.size(12.dp))
                    Text("Starting…")
                }

                is ShareStatus.Ready -> ReadyContent(status, onStop)
            }
        }
    }
}

@Composable
private fun ReadyContent(status: ShareStatus.Ready, onStop: () -> Unit) {
    val hasWifiStep = status.mode == ShareMode.HOTSPOT && status.ssid != null
    var step by rememberSaveable(status.url) { mutableIntStateOf(if (hasWifiStep) 1 else 2) }

    if (hasWifiStep) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            StepButton("1. Join Wi-Fi", step == 1, Modifier.weight(1f)) { step = 1 }
            StepButton("2. Open page", step == 2, Modifier.weight(1f)) { step = 2 }
        }
    }

    if (step == 1 && hasWifiStep) {
        Text("On iPhone: open the Camera, point it at this code and tap \"Join\".", fontWeight = FontWeight.SemiBold)
        QrImage(QrCode.wifiPayload(status.ssid!!, status.password))
        SelectionContainer {
            Column {
                Text("Wi-Fi name: ${status.ssid}", fontFamily = FontFamily.Monospace)
                if (!status.password.isNullOrEmpty()) {
                    Text("Password: ${status.password}", fontFamily = FontFamily.Monospace)
                }
            }
        }
        Text(
            "Mac: join this Wi-Fi from the menu bar. The iPhone may say \"No Internet Connection\"; that's normal.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(onClick = { step = 2 }, modifier = Modifier.fillMaxWidth()) { Text("Joined → next") }
    } else if (status.url == null) {
        // Hotspot is running but its address could not be detected on this phone.
        Text("Almost there: one manual step.", fontWeight = FontWeight.SemiBold)
        Text(
            "1. On the iPhone open Settings › Wi-Fi and tap (i) next to \"${status.ssid}\".\n" +
                "2. Look at \"Router\" (for example 192.168.49.1).\n" +
                "3. In Safari, type the address below, replacing ROUTER with that number:"
        )
        SelectionContainer {
            Text("http://ROUTER:${status.port}/?k=${status.token}", fontFamily = FontFamily.Monospace)
        }
        Text(
            "Mac: System Settings › Wi-Fi › Details › TCP/IP › Router.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        status.diagnostics?.let {
            SelectionContainer {
                Text(
                    "Debug info (please send to developer): $it",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    } else {
        Text(
            if (status.mode == ShareMode.WIFI) "Make sure the iPhone/Mac is on the same Wi-Fi, then scan with the Camera."
            else "Now scan this code with the iPhone Camera. It opens in Safari.",
            fontWeight = FontWeight.SemiBold,
        )
        QrImage(status.url)
        Text("Or type this in Safari:", style = MaterialTheme.typography.bodySmall)
        SelectionContainer { Text(status.url, fontFamily = FontFamily.Monospace) }
    }

    OutlinedButton(onClick = onStop, modifier = Modifier.fillMaxWidth()) { Text("Stop sharing") }
}

@Composable
private fun StepButton(label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    if (selected) Button(onClick = onClick, modifier = modifier) { Text(label) }
    else OutlinedButton(onClick = onClick, modifier = modifier) { Text(label) }
}

@Composable
private fun QrImage(text: String) {
    val bitmap = remember(text) { QrCode.bitmap(text).asImageBitmap() }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
        Image(
            bitmap = bitmap,
            contentDescription = "QR code",
            modifier = Modifier
                .size(240.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Color.White)
                .padding(8.dp),
        )
    }
}

@Composable
private fun SectionHeader(title: String, action: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        action()
    }
}

@Composable
private fun OutgoingRow(file: OutgoingFile, context: Context, onRemove: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                size(context, file.size),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(onClick = onRemove) { Text("Remove") }
    }
}

@Composable
private fun IncomingRow(file: IncomingFile, context: Context) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            when {
                file.failed -> Text("Failed", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                file.done -> Text(
                    "Saved · ${size(context, file.total)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                else -> {
                    val p = if (file.total > 0) file.received.toFloat() / file.total else 0f
                    LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                    Text(
                        "${size(context, file.received)} / ${size(context, file.total)}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
        if (file.done && file.uri != null) {
            TextButton(onClick = { openFile(context, file) }) { Text("Open") }
        }
    }
}

private fun openFile(context: Context, file: IncomingFile) {
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(file.uri, file.mime)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(context, "No app can open this file type", Toast.LENGTH_SHORT).show()
    }
}

private fun size(context: Context, bytes: Long): String =
    if (bytes < 0) "Unknown size" else Formatter.formatShortFileSize(context, bytes)
