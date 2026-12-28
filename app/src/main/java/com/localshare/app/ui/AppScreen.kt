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
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.localshare.app.RemoteConnection
import com.localshare.app.ShareMode
import com.localshare.app.ShareStatus
import com.localshare.app.ShareViewModel
import com.localshare.app.data.IncomingFile
import com.localshare.app.data.OutgoingFile
import com.localshare.app.net.PeerTransferRequest

private const val FILE_ROW_INSET = 68 // 16 padding + 40 mark + 12 gap, in dp

@Composable
fun AppScreen(vm: ShareViewModel) {
    val context = LocalContext.current
    val status by vm.status.collectAsStateWithLifecycle()
    val outgoing by vm.store.outgoing.collectAsStateWithLifecycle()
    val incoming by vm.store.incoming.collectAsStateWithLifecycle()
    val remote by vm.remote.collectAsStateWithLifecycle()
    val pendingConnection by vm.pendingConnection.collectAsStateWithLifecycle()
    val pendingPeerRequests by vm.pendingPeerRequests.collectAsStateWithLifecycle()
    val peerMessage by vm.peerMessage.collectAsStateWithLifecycle()
    var selectedTransferTab by rememberSaveable { mutableIntStateOf(0) }
    var showManualConnect by rememberSaveable { mutableStateOf(false) }
    val remoteHost = remote?.host
    LaunchedEffect(remoteHost) {
        if (remoteHost != null) selectedTransferTab = 1
    }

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
        vm.addOutgoing(uris, persistAccess = true)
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

    val scanQr = {
        GmsBarcodeScanning.getClient(
            context,
            GmsBarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
                .build(),
        ).startScan()
            .addOnSuccessListener { code -> code.rawValue?.let(vm::connectFromQr) }
            .addOnFailureListener {
                Toast.makeText(
                    context,
                    "The QR scanner isn't available. Enter the address and code instead.",
                    Toast.LENGTH_LONG,
                ).show()
                showManualConnect = true
            }
        Unit
    }

    Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
        // Single centered column; capped width keeps line length comfortable on tablets.
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                modifier = Modifier.fillMaxHeight().widthIn(max = 640.dp).fillMaxWidth(),
                contentPadding = PaddingValues(
                    start = 16.dp, end = 16.dp,
                    top = padding.calculateTopPadding() + 12.dp,
                    bottom = padding.calculateBottomPadding() + 40.dp,
                ),
            ) {
                item { LargeTitleHeader(status = status, remote = remote) }

                // One phone shows a QR (sender), the other scans it (receiver): show only the section for this phone's role.
                if (remote == null) {
                    item {
                        ShareSection(
                            status = status,
                            onStartHotspot = startHotspot,
                            onStartWifi = { vm.start(ShareMode.WIFI) },
                            onStop = vm::stop,
                        )
                    }
                }

                if (remote != null || (status !is ShareStatus.Ready && status !is ShareStatus.Starting)) {
                    item {
                        PeerSection(
                            remote = remote,
                            message = peerMessage,
                            onDisconnect = vm::disconnectRemote,
                            onScanQr = scanQr,
                            onEnterCode = { showManualConnect = true },
                            onClearMessage = vm::clearPeerMessage,
                        )
                    }
                }

                item {
                    SegmentedControl(
                        options = listOf("Send · ${outgoing.size}", "Receive · ${incoming.size}"),
                        selected = selectedTransferTab,
                        onSelect = { selectedTransferTab = it },
                        modifier = Modifier.padding(top = 28.dp),
                    )
                }

                if (selectedTransferTab == 0) {
                    item { Column {
                        GroupHeader("Ready to send") {
                            if (outgoing.isNotEmpty()) {
                                TextButton(
                                    onClick = vm.store::clearOutgoing,
                                    modifier = Modifier.heightIn(min = 44.dp),
                                ) { Text("Clear", style = MaterialTheme.typography.bodyLarge) }
                            }
                        }
                        GroupCard(shape = groupShape(isFirst = true, isLast = outgoing.isEmpty())) {
                            Column(
                                Modifier.padding(GroupPadding),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    TintedButton(
                                        "Add photos",
                                        // Document picker returns the untouched original file (name, EXIF, no transcoding).
                                        onClick = { docPicker.launch(arrayOf("image/*", "video/*", "audio/*")) },
                                        modifier = Modifier.weight(1f),
                                    )
                                    TintedButton(
                                        "Add files",
                                        onClick = { docPicker.launch(arrayOf("*/*")) },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                                TintedButton(
                                    "Add a folder",
                                    onClick = { folderPicker.launch(null) },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    } }
                    itemsIndexed(outgoing, key = { _, file -> "out-" + file.id }) { index, file ->
                        GroupCard(shape = groupShape(isFirst = false, isLast = index == outgoing.lastIndex)) {
                            GroupDivider(if (index == 0) 0.dp else FILE_ROW_INSET.dp)
                            OutgoingRow(file, context) { vm.store.removeOutgoing(file.id) }
                        }
                    }
                    item {
                        GroupFooter(
                            if (outgoing.isEmpty()) {
                                "Choose what the other device can receive. Or choose Air Share from your Gallery or Files share menu."
                            } else {
                                "Originals are sent as they are: same name, same quality."
                            },
                        )
                    }
                } else {
                    item { Column {
                        GroupHeader("Received on this phone") {
                            if (incoming.any { it.done || it.failed }) {
                                TextButton(
                                    onClick = vm.store::clearFinishedIncoming,
                                    modifier = Modifier.heightIn(min = 44.dp),
                                ) { Text("Clear list", style = MaterialTheme.typography.bodyLarge) }
                            }
                        }
                        if (incoming.isEmpty()) {
                            GroupCard {
                                Text(
                                    "No files yet",
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = GroupPadding, vertical = 22.dp),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    } }
                    val received = incoming.asReversed()
                    itemsIndexed(received, key = { _, file -> "in-" + file.id }) { index, file ->
                        GroupCard(shape = groupShape(isFirst = index == 0, isLast = index == received.lastIndex)) {
                            if (index > 0) GroupDivider(FILE_ROW_INSET.dp)
                            IncomingRow(file, context)
                        }
                    }
                    item {
                        GroupFooter("Files sent from the other device appear here. Photos go to Pictures, videos to Movies, and other files to Downloads.")
                    }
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
    if (showManualConnect) {
        ManualConnectDialog(
            onConnect = vm::connectManually,
            onDismiss = { showManualConnect = false },
        )
    }
    pendingConnection?.let { peer ->
        AlertDialog(
            onDismissRequest = vm::cancelConnection,
            shape = RoundedCornerShape(16.dp),
            title = { Text("Connect to this phone?") },
            text = {
                Text(
                    "Address: ${peer.host}\n\nOnly connect to a phone you can see in front of you. Its shared files will download here, and files you add under Send will be sent to it.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(onClick = vm::confirmConnection, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("Connect", style = MaterialTheme.typography.labelLarge)
                }
            },
            dismissButton = {
                TextButton(onClick = vm::cancelConnection, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("Cancel", style = MaterialTheme.typography.bodyLarge)
                }
            },
        )
    }
}

@Composable
private fun LargeTitleHeader(status: ShareStatus, remote: RemoteConnection?) {
    val air = LocalAirColors.current
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("Air Share", style = MaterialTheme.typography.headlineLarge, color = MaterialTheme.colorScheme.onBackground)
        Text(
            "Send photos and files to devices next to you. No internet needed.",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val pill: Pair<String, Color>? = when {
            remote != null && remote.reachable -> "Connected to ${remote.name}" to air.success
            remote != null -> "Reconnecting to ${remote.name}…" to MaterialTheme.colorScheme.onSurfaceVariant
            status is ShareStatus.Ready ->
                (if (status.mode == ShareMode.HOTSPOT) "Sharing · Phone hotspot" else "Sharing · Same Wi-Fi") to air.success
            status is ShareStatus.Starting -> "Starting…" to MaterialTheme.colorScheme.onSurfaceVariant
            else -> null
        }
        if (pill != null) {
            Spacer(Modifier.height(2.dp))
            StatusPill(pill.first, pill.second)
        }
    }
}

@Composable
private fun ShareSection(
    status: ShareStatus,
    onStartHotspot: () -> Unit,
    onStartWifi: () -> Unit,
    onStop: () -> Unit,
) = Column {
    GroupHeader("Share from this phone")
    when (status) {
        ShareStatus.Idle, is ShareStatus.Error -> {
            GroupCard {
                if (status is ShareStatus.Error) {
                    Row(
                        Modifier.padding(start = GroupPadding, end = GroupPadding, top = GroupPadding),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RoundMark("!", LocalAirColors.current.destructive, MaterialTheme.colorScheme.surface, 24.dp)
                        Text(
                            status.message,
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
                Column(Modifier.padding(GroupPadding), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    PrimaryButton("Start phone hotspot", onStartHotspot, Modifier.fillMaxWidth())
                    Text(
                        "Direct connection. No router or internet needed.",
                        modifier = Modifier.padding(horizontal = 4.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    TintedButton("Use the same Wi-Fi", onStartWifi, Modifier.fillMaxWidth())
                    Text(
                        "For a Wi-Fi you trust, like home or office. Transfers stay on your local network.",
                        modifier = Modifier.padding(horizontal = 4.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            GroupFooter("The other device scans a QR code from this phone to connect.")
        }

        ShareStatus.Starting -> GroupCard {
            Row(
                Modifier.padding(GroupPadding).heightIn(min = 24.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
                Text("Setting up your local link…", style = MaterialTheme.typography.bodyLarge)
            }
        }

        is ShareStatus.Ready -> ReadyContent(status, onStop)
    }
}

@Composable
private fun PeerSection(
    remote: RemoteConnection?,
    message: String?,
    onDisconnect: () -> Unit,
    onScanQr: () -> Unit,
    onEnterCode: () -> Unit,
    onClearMessage: () -> Unit,
) = Column {
    val air = LocalAirColors.current
    if (remote != null) {
        GroupHeader("Connected phone")
        GroupCard {
            Row(
                Modifier.padding(GroupPadding),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                RoundMark(
                    remote.name.trim().take(1).uppercase().ifEmpty { "?" },
                    air.accentFill,
                    air.onAccentFill,
                    40.dp,
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        remote.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        if (remote.reachable) "Connected · syncing both ways" else "Trying to reach ${remote.host}…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (remote.reachable) air.success else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            MessageRow(message, onClearMessage)
            GroupDivider()
            RowButton("Disconnect", onDisconnect, color = air.destructive)
        }
        GroupFooter(
            if (remote.reachable) {
                "Files the other phone adds download here automatically. Files you add under Send go to it automatically."
            } else {
                "Make sure both phones are on the same Wi-Fi or hotspot."
            },
        )
    } else {
        GroupHeader("Receive from another phone")
        GroupCard {
            Column(Modifier.padding(GroupPadding), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TintedButton("Scan QR from other phone", onScanQr, Modifier.fillMaxWidth())
                TintedButton("Enter address and code", onEnterCode, Modifier.fillMaxWidth())
            }
            MessageRow(message, onClearMessage)
        }
        GroupFooter("On the sending phone, tap Start phone hotspot or Use the same Wi-Fi to show a QR code, then scan it here. Files sync both ways automatically, like the browser page.")
    }
}

@Composable
private fun MessageRow(message: String?, onClearMessage: () -> Unit) {
    if (message == null) return
    GroupDivider()
    Row(
        Modifier.padding(start = GroupPadding, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            message,
            modifier = Modifier.weight(1f).padding(vertical = 10.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = onClearMessage, modifier = Modifier.heightIn(min = 44.dp)) { Text("Dismiss") }
    }
}

@Composable
private fun ManualConnectDialog(
    onConnect: (address: String, code: String) -> String?,
    onDismiss: () -> Unit,
) {
    var address by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(16.dp),
        title = { Text("Enter address and code") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "Both are shown on the other phone, on the same screen as its QR code.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it; error = null },
                    label = { Text("Address") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
                )
                OutlinedTextField(
                    value = code,
                    onValueChange = { code = it; error = null },
                    label = { Text("Code") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Characters,
                        autoCorrectEnabled = false,
                    ),
                )
                error?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = LocalAirColors.current.destructive,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    error = onConnect(address, code)
                    if (error == null) onDismiss()
                },
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("Continue", style = MaterialTheme.typography.labelLarge) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Cancel", style = MaterialTheme.typography.bodyLarge)
            }
        },
    )
}

@Composable
private fun PeerApprovalDialog(
    request: PeerTransferRequest,
    onApprove: () -> Unit,
    onDecline: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDecline,
        shape = RoundedCornerShape(16.dp),
        title = { Text("Receive files from ${request.sender}?") },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 300.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("${request.files.size} file(s):", style = MaterialTheme.typography.bodyMedium)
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
            TextButton(onClick = onApprove, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Receive", style = MaterialTheme.typography.labelLarge)
            }
        },
        dismissButton = {
            TextButton(onClick = onDecline, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("Decline", style = MaterialTheme.typography.bodyLarge)
            }
        },
    )
}

@Composable
private fun ReadyContent(status: ShareStatus.Ready, onStop: () -> Unit) {
    val context = LocalContext.current
    val air = LocalAirColors.current
    val hasWifiStep = status.mode == ShareMode.HOTSPOT && status.ssid != null
    var step by rememberSaveable(status.url) { mutableIntStateOf(if (hasWifiStep) 1 else 2) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (hasWifiStep) {
            SegmentedControl(
                options = listOf("1. Join Wi-Fi", "2. Open page"),
                selected = step - 1,
                onSelect = { step = it + 1 },
            )
        }

        if (step == 1 && hasWifiStep) {
            PairingPass(
                top = { QrImage(QrCode.wifiPayload(status.ssid!!, status.password)) },
                details = {
                    SelectionContainer {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            PassField("Wi-Fi name", status.ssid!!)
                            if (!status.password.isNullOrEmpty()) PassField("Password", status.password)
                        }
                    }
                },
            )
            Instruction(
                "Phone: scan to join the Wi-Fi. MacBook: open the Wi-Fi menu, select \"${status.ssid}\", and enter the password. A \"No internet\" message is expected; the connection is only for file transfer.",
            )
            PrimaryButton("I’m connected", { step = 2 }, Modifier.fillMaxWidth())
        } else if (status.url == null) {
            GroupCard {
                Column(Modifier.padding(GroupPadding), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Find the router address", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "On the other device, open details for \"${status.ssid}\" in Wi-Fi settings. Use its Router or Gateway address in the link below:",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    SelectionContainer {
                        Text(
                            "http://ROUTER:${status.port}/?k=${status.token}",
                            style = MaterialTheme.typography.bodyMedium,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                    Text(
                        "Replace ROUTER with that address, then open the link in a browser.",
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
                }
            }
        } else {
            PairingPass(
                top = { QrImage(status.url) },
                details = {
                    Text(
                        "10-character code (not case-sensitive)".uppercase(),
                        style = MaterialTheme.typography.labelSmall,
                        color = PassSecondary,
                        letterSpacing = 0.6.sp,
                    )
                    SelectionContainer {
                        Text(
                            status.token.uppercase(),
                            style = MaterialTheme.typography.headlineMedium.copy(
                                fontFamily = FontFamily.Monospace,
                                letterSpacing = 4.sp,
                            ),
                            color = PassInk,
                        )
                    }
                },
            )
            Instruction(
                if (status.mode == ShareMode.HOTSPOT) {
                    "Phone: scan the QR code to open the transfer page. MacBook: stay on the Wi-Fi from step 1, open the address below in Safari, then enter the code."
                } else {
                    "Phone: scan the QR code to open the transfer page. MacBook: connect to the same Wi-Fi as this phone, open the address below in Safari, then enter the code."
                },
            )
        }
    }

    if (status.url != null && step == 2) {
        GroupHeader("Open on a Mac")
        GroupCard {
            SelectionContainer {
                Column(Modifier.padding(horizontal = GroupPadding, vertical = 12.dp)) {
                    Text("Address", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        status.url.substringBefore("#"),
                        style = MaterialTheme.typography.bodyLarge,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
            GroupDivider()
            Row(
                Modifier.padding(GroupPadding),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TintedButton(
                    "Copy link",
                    onClick = {
                        context.getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText("Air Share link", status.url))
                        Toast.makeText(context, "Link copied", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.weight(1f),
                )
                PrimaryButton("Share link", { shareLink(context, status.url) }, Modifier.weight(1f))
            }
        }
        if (status.mode == ShareMode.WIFI) {
            GroupFooter(
                "Trusted Wi-Fi only. Use Same Wi-Fi on a network you trust (home or office). On café or public Wi-Fi, use Phone hotspot instead: it's a private network only your devices can join.",
                color = air.destructive,
            )
        } else {
            GroupFooter(
                "If the page won't open on another Android phone, it may be using mobile data instead of this no-internet Wi-Fi. Temporarily turn off mobile data or disable automatic switching to mobile data, then try again. Or connect both phones to the same Wi-Fi and use Same Wi-Fi.",
            )
        }
    }

    Spacer(Modifier.height(20.dp))
    GroupCard {
        RowButton("Stop sharing", onStop, color = air.destructive)
    }
}

@Composable
private fun Instruction(text: String) {
    Text(
        text,
        modifier = Modifier.padding(horizontal = GroupPadding),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun PassField(label: String, value: String) {
    Column {
        Text(label.uppercase(), style = MaterialTheme.typography.labelSmall, color = PassSecondary, letterSpacing = 0.6.sp)
        Text(value, style = MaterialTheme.typography.bodyLarge, fontFamily = FontFamily.Monospace, color = PassInk)
    }
}

@Composable
private fun QrImage(text: String) {
    val bitmap = remember(text) { QrCode.bitmap(text).asImageBitmap() }
    Image(
        bitmap = bitmap,
        contentDescription = "QR code",
        modifier = Modifier.size(220.dp),
    )
}

@Composable
private fun OutgoingRow(file: OutgoingFile, context: Context, onRemove: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(start = GroupPadding, end = 4.dp, top = 8.dp, bottom = 8.dp),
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
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Text(
                size(context, file.size),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(
            onClick = onRemove,
            modifier = Modifier.heightIn(min = 44.dp),
            contentPadding = PaddingValues(horizontal = 12.dp),
        ) { Text("Remove", style = MaterialTheme.typography.bodyLarge, color = LocalAirColors.current.destructive) }
    }
}

@Composable
private fun IncomingRow(file: IncomingFile, context: Context) {
    val air = LocalAirColors.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(start = GroupPadding, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        FileTypeMark(fileMark(file.mime))
        Column(Modifier.weight(1f).padding(end = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            if (file.folderPath.isNotEmpty()) {
                Text(
                    file.folderPath,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            when {
                file.failed -> Text(
                    "Transfer failed",
                    color = air.destructive,
                    style = MaterialTheme.typography.bodySmall,
                )
                file.done -> Text(
                    "✓ Saved · ${size(context, file.total)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = air.success,
                )
                else -> {
                    val p = if (file.total > 0) file.received.toFloat() / file.total else 0f
                    LinearProgressIndicator(
                        progress = { p },
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = air.grayFill,
                        strokeCap = StrokeCap.Round,
                    )
                    Text(
                        "${size(context, file.received)} of ${size(context, file.total)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (file.done && file.uri != null) {
            TextButton(
                onClick = { openFile(context, file) },
                modifier = Modifier.heightIn(min = 44.dp),
                contentPadding = PaddingValues(horizontal = 12.dp),
            ) { Text("Open", style = MaterialTheme.typography.bodyLarge) }
        }
    }
}

@Composable
private fun FileTypeMark(label: String) {
    Surface(
        modifier = Modifier.size(40.dp),
        shape = RoundedCornerShape(9.dp),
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
    mime.startsWith("audio/") -> "AUD"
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
