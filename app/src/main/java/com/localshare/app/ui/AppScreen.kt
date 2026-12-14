package com.localshare.app.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.text.format.Formatter
import android.widget.Toast
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localshare.app.R
import com.localshare.app.ShareMode
import com.localshare.app.ShareStatus
import com.localshare.app.ShareViewModel
import com.localshare.app.data.IncomingFile
import com.localshare.app.data.OutgoingFile
import com.localshare.app.net.PeerDevice
import com.localshare.app.net.PeerTransferRequest

@Composable
fun AppScreen(vm: ShareViewModel) {
    val context = LocalContext.current
    val status by vm.status.collectAsStateWithLifecycle()
    val outgoing by vm.store.outgoing.collectAsStateWithLifecycle()
    val incoming by vm.store.incoming.collectAsStateWithLifecycle()
    val nearbyPeers by vm.nearbyPeers.collectAsStateWithLifecycle()
    val isDiscoveringPeers by vm.isDiscoveringPeers.collectAsStateWithLifecycle()
    val isSendingToPeer by vm.isSendingToPeer.collectAsStateWithLifecycle()
    val pendingPeerRequests by vm.pendingPeerRequests.collectAsStateWithLifecycle()
    val peerMessage by vm.peerMessage.collectAsStateWithLifecycle()
    var selectedTransferTab by rememberSaveable { mutableIntStateOf(0) }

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

    val folderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
                vm.addOutgoingFolder(uri) { message ->
                    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                Toast.makeText(
                    context,
                    "Could not read that folder: ${e.message ?: "access denied"}",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 20.dp, end = 20.dp,
                top = padding.calculateTopPadding() + 24.dp,
                bottom = padding.calculateBottomPadding() + 32.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        BrandMark()
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("Air Share", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                            Text(
                                "LOCAL  ·  PRIVATE  ·  DIRECT",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                letterSpacing = 1.1.sp,
                            )
                        }
                    }
                    Text(
                        "Move photos and files directly between your devices.",
                        style = MaterialTheme.typography.bodyLarge,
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

            if (status is ShareStatus.Ready) {
                item {
                    PeerConnectionCard(
                        peers = nearbyPeers,
                        outgoingCount = outgoing.size,
                        isDiscovering = isDiscoveringPeers,
                        isSending = isSendingToPeer,
                        message = peerMessage,
                        onDiscover = vm::discoverPeers,
                        onStopDiscovering = vm::stopDiscoveringPeers,
                        onSend = vm::sendToPeer,
                        onScanQr = {
                            GmsBarcodeScanning.getClient(
                                context,
                                GmsBarcodeScannerOptions.Builder()
                                    .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
                                    .build(),
                            ).startScan()
                                .addOnSuccessListener { code -> code.rawValue?.let(vm::connectFromQr) }
                                .addOnFailureListener {
                                    Toast.makeText(context, "Could not open the QR scanner.", Toast.LENGTH_LONG).show()
                                }
                        },
                        onClearMessage = vm::clearPeerMessage,
                    )
                }
            }

            item {
                TransferTabs(
                    selected = selectedTransferTab,
                    outgoingCount = outgoing.size,
                    incomingCount = incoming.size,
                    onSelect = { selectedTransferTab = it },
                )
            }

            if (selectedTransferTab == 0) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Column(
                            Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            SectionHeader("Ready to send") {
                                if (outgoing.isNotEmpty()) {
                                    TextButton(
                                        onClick = vm.store::clearOutgoing,
                                        modifier = Modifier.heightIn(min = 44.dp),
                                    ) { Text("Clear") }
                                }
                            }
                            Text(
                                "Choose what the other device can receive.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    // Document picker returns the untouched original file (name, EXIF, no transcoding).
                                    onClick = { docPicker.launch(arrayOf("image/*", "video/*", "audio/*")) },
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                    shape = RoundedCornerShape(14.dp),
                                ) { Text("Add photos") }
                                OutlinedButton(
                                    onClick = { docPicker.launch(arrayOf("*/*")) },
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                    shape = RoundedCornerShape(14.dp),
                                ) { Text("Add files") }
                            }
                            OutlinedButton(
                                onClick = { folderPicker.launch(null) },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                shape = RoundedCornerShape(14.dp),
                            ) { Text("Add a folder") }
                            if (outgoing.isEmpty()) {
                                Text(
                                    "Or choose Air Share from your Gallery or Files share menu.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                    }
                }
                items(outgoing, key = { "out-" + it.id }) { file ->
                    OutgoingRow(file, context) { vm.store.removeOutgoing(file.id) }
                }
            } else {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Column(
                            Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            SectionHeader("Received on this phone") {
                                if (incoming.any { it.done || it.failed }) {
                                    TextButton(
                                        onClick = vm.store::clearFinishedIncoming,
                                        modifier = Modifier.heightIn(min = 44.dp),
                                    ) { Text("Clear list") }
                                }
                            }
                            if (incoming.isEmpty()) {
                                Text(
                                    "Files sent from the other device appear here. Photos go to Pictures, videos to Movies, and other files to Downloads.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                items(incoming.asReversed(), key = { "in-" + it.id }) { file ->
                    IncomingRow(file, context)
                }
            }
        }
    }
    pendingPeerRequests.firstOrNull()?.let { request ->
        PeerApprovalDialog(
            request = request,
            onApprove = { vm.decidePeerRequest(request.id, true) },
            onDecline = { vm.decidePeerRequest(request.id, false) },
        )
    }
}

@Composable
private fun TransferTabs(
    selected: Int,
    outgoingCount: Int,
    incomingCount: Int,
    onSelect: (Int) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(16.dp))
            .padding(4.dp)
            .selectableGroup(),
    ) {
        listOf("Send" to outgoingCount, "Receive" to incomingCount).forEachIndexed { index, (label, count) ->
            val isSelected = selected == index
            Box(
                Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .background(
                        if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent,
                        RoundedCornerShape(12.dp),
                    )
                    .selectable(
                        selected = isSelected,
                        role = Role.Tab,
                        onClick = { onSelect(index) },
                    )
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "$label  $count",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = if (isSelected) {
                        MaterialTheme.colorScheme.onPrimary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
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
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            when (status) {
                ShareStatus.Idle, is ShareStatus.Error -> {
                    if (status is ShareStatus.Error) {
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.errorContainer,
                        ) {
                            Text(
                                status.message,
                                modifier = Modifier.padding(12.dp),
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                    Text(
                        "Start local sharing",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "Choose how this phone and the other device connect.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Button(
                        onClick = onStartHotspot,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Text("Start phone hotspot")
                    }
                    Text(
                        "Direct connection. No router or internet needed.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = onStartWifi,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Text("Use the same Wi-Fi")
                    }
                    Text(
                        "Transfers stay on your local network.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                ShareStatus.Starting -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(24.dp))
                    Spacer(Modifier.size(12.dp))
                    Text("Setting up your local link…", style = MaterialTheme.typography.bodyLarge)
                }

                is ShareStatus.Ready -> ReadyContent(status, onStop)
            }
        }
    }
}

@Composable
private fun PeerConnectionCard(
    peers: List<PeerDevice>,
    outgoingCount: Int,
    isDiscovering: Boolean,
    isSending: Boolean,
    message: String?,
    onDiscover: () -> Unit,
    onStopDiscovering: () -> Unit,
    onSend: (PeerDevice) -> Unit,
    onScanQr: () -> Unit,
    onClearMessage: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Connect to another Air Share app", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text(
                "Both phones need Air Share open and sharing active on the same Wi-Fi. Or start Phone hotspot on either phone, join it from the other phone, then choose Same Wi-Fi there. No browser is needed.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (isDiscovering) {
                OutlinedButton(
                    onClick = onStopDiscovering,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = RoundedCornerShape(14.dp),
                ) { Text("Stop finding devices") }
            } else {
                Button(
                    onClick = onDiscover,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = RoundedCornerShape(14.dp),
                ) { Text("Find nearby Air Share apps") }
            }
            OutlinedButton(
                onClick = onScanQr,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                shape = RoundedCornerShape(14.dp),
            ) { Text("Scan QR from other phone") }
            if (isDiscovering && peers.isEmpty()) {
                Text(
                    "Searching on the local network…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            peers.forEach { peer ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(peer.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                        Text(peer.host, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Button(
                        onClick = { onSend(peer) },
                        enabled = outgoingCount > 0 && !isSending,
                        shape = RoundedCornerShape(12.dp),
                    ) { Text(if (isSending) "Sending…" else "Send") }
                }
            }
            if (message != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        message,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(onClick = onClearMessage) { Text("Dismiss") }
                }
            }
            if (isDiscovering && peers.isNotEmpty() && outgoingCount == 0) {
                Text(
                    "Add files or a folder before sending.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun PeerApprovalDialog(
    request: PeerTransferRequest,
    onApprove: () -> Unit,
    onDecline: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDecline,
        title = { Text("Receive files from ${request.sender}?") },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 300.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("${request.files.size} file(s):")
                LazyColumn {
                    items(request.files, key = { it.id }) { file ->
                        Text(
                            if (file.folder.isBlank()) file.name else "${file.folder}/${file.name}",
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onApprove) { Text("Receive") }
        },
        dismissButton = {
            TextButton(onClick = onDecline) { Text("Decline") }
        },
    )
}

@Composable
private fun ReadyContent(status: ShareStatus.Ready, onStop: () -> Unit) {
    val context = LocalContext.current
    val hasWifiStep = status.mode == ShareMode.HOTSPOT && status.ssid != null
    var step by rememberSaveable(status.url) { mutableIntStateOf(if (hasWifiStep) 1 else 2) }

    if (hasWifiStep) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            StepButton("1. Join Wi-Fi", step == 1, Modifier.weight(1f)) { step = 1 }
            StepButton("2. Open page", step == 2, Modifier.weight(1f)) { step = 2 }
        }
    }

    if (step == 1 && hasWifiStep) {
        Text(
            "Phone: scan to join the shown Wi-Fi. MacBook: open the Wi-Fi menu, select \"${status.ssid}\", and enter the password below.",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        QrImage(QrCode.wifiPayload(status.ssid!!, status.password))
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
        ) {
            SelectionContainer {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Wi-Fi name", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(status.ssid!!, style = MaterialTheme.typography.bodyLarge, fontFamily = FontFamily.Monospace)
                    if (!status.password.isNullOrEmpty()) {
                        Text("Password", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(status.password, style = MaterialTheme.typography.bodyLarge, fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }
        Text(
            "A \"No internet\" message is expected; the connection is only for file transfer.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(
            onClick = { step = 2 },
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            shape = RoundedCornerShape(16.dp),
        ) { Text("I’m connected") }
    } else if (status.url == null) {
        Text("Find the router address", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(
            "On the other device, open details for \"${status.ssid}\" in Wi-Fi settings. Use its Router or Gateway address in the link below:"
        )
        SelectionContainer {
            Text("http://ROUTER:${status.port}/?k=${status.token}", fontFamily = FontFamily.Monospace)
        }
        Text(
            "Replace ROUTER with that address, then open the link in a browser.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        status.diagnostics?.let {
            SelectionContainer {
                Text(
                    "Debug info (please send to developer): $it",
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    } else {
        Text(
            if (status.mode == ShareMode.HOTSPOT) {
                "Phone: scan the QR code to open the transfer page. MacBook: connect to the Wi-Fi shown above, open the address below in Safari, then enter the code."
            } else {
                "Phone: scan the QR code to open the transfer page. MacBook: connect to the same Wi-Fi as Android, open the address below in Safari, then enter the code."
            },
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        QrImage(status.url)
        Text("MacBook manual entry:", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceVariant,
        ) {
            SelectionContainer {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Address", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(status.url.substringBefore("#"), style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace)
                }
            }
        }
        Text(
            "8-character code (not case-sensitive)",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
        ) {
            SelectionContainer {
                Text(
                    status.token.uppercase(),
                    modifier = Modifier.padding(14.dp),
                    style = MaterialTheme.typography.headlineSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 2.sp,
                    ),
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }
        Text(
            "Open the address in a browser and enter the code on the page. Uppercase or lowercase is fine. It only works while sharing is active on the same local network.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = {
                    context.getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("Air Share link", status.url))
                    Toast.makeText(context, "Link copied", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                shape = RoundedCornerShape(14.dp),
            ) { Text("Copy link") }
            Button(
                onClick = { shareLink(context, status.url) },
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                shape = RoundedCornerShape(14.dp),
            ) { Text("Share link") }
        }
        if (status.mode == ShareMode.HOTSPOT) {
            Text(
                "If the page won't open on another Android phone, it may be using mobile data instead of this no-internet Wi-Fi. Temporarily turn off mobile data or disable automatic switching to mobile data, then try again. Alternatively, connect both phones to the same Wi-Fi and use Same Wi-Fi.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    OutlinedButton(
        onClick = onStop,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        shape = RoundedCornerShape(16.dp),
    ) { Text("Stop sharing") }
}

@Composable
private fun StepButton(label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    if (selected) {
        Button(
            onClick = onClick,
            modifier = modifier.heightIn(min = 48.dp),
            shape = RoundedCornerShape(14.dp),
        ) { Text(label) }
    } else {
        OutlinedButton(
            onClick = onClick,
            modifier = modifier.heightIn(min = 48.dp),
            shape = RoundedCornerShape(14.dp),
        ) { Text(label) }
    }
}

@Composable
private fun QrImage(text: String) {
    val bitmap = remember(text) { QrCode.bitmap(text).asImageBitmap() }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = Color.White,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Image(
                bitmap = bitmap,
                contentDescription = "QR code",
                modifier = Modifier
                    .size(240.dp)
                    .padding(10.dp),
            )
        }
    }
}

@Composable
private fun BrandMark() {
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(RoundedCornerShape(16.dp)),
    ) {
        Image(
            painter = painterResource(R.drawable.ic_launcher_background),
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
        )
        Image(
            painter = painterResource(R.drawable.ic_launcher_foreground),
            contentDescription = null,
            modifier = Modifier.fillMaxSize(),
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
        Text(
            title,
            modifier = Modifier.weight(1f).padding(end = 8.dp),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        action()
    }
}

@Composable
private fun OutgoingRow(file: OutgoingFile, context: Context, onRemove: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            FileTypeMark(fileMark(file.mime))
            Column(Modifier.weight(1f)) {
                Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                if (file.folderPath.isNotEmpty()) {
                    Text(
                        file.folderPath,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Text(
                    size(context, file.size),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(
                onClick = onRemove,
                modifier = Modifier.heightIn(min = 44.dp),
                contentPadding = PaddingValues(horizontal = 10.dp),
            ) { Text("Remove") }
        }
    }
}

@Composable
private fun IncomingRow(file: IncomingFile, context: Context) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            FileTypeMark(fileMark(file.mime))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
                if (file.folderPath.isNotEmpty()) {
                    Text(
                        file.folderPath,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                when {
                    file.failed -> Text(
                        "Transfer failed",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    file.done -> Text(
                        "Saved · ${size(context, file.total)}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                    else -> {
                        val p = if (file.total > 0) file.received.toFloat() / file.total else 0f
                        LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                        Text(
                            "${size(context, file.received)} / ${size(context, file.total)}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if (file.done && file.uri != null) {
                TextButton(
                    onClick = { openFile(context, file) },
                    modifier = Modifier.heightIn(min = 44.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp),
                ) { Text("Open") }
            }
        }
    }
}

@Composable
private fun FileTypeMark(label: String) {
    Surface(
        modifier = Modifier.size(44.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

private fun fileMark(mime: String): String = when {
    mime.startsWith("image/") -> "IMG"
    mime.startsWith("video/") -> "VID"
    mime == "application/pdf" -> "PDF"
    else -> "FILE"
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

private fun shareLink(context: Context, link: String) {
    val sendIntent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, link)
    }
    try {
        context.startActivity(Intent.createChooser(sendIntent, "Share Air Share link"))
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(context, "No app can share this link", Toast.LENGTH_SHORT).show()
    }
}

private fun size(context: Context, bytes: Long): String =
    if (bytes < 0) "Unknown size" else Formatter.formatShortFileSize(context, bytes)
