package com.localshare.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.content.IntentCompat
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.localshare.app.ui.AppScreen
import com.localshare.app.ui.LocalShareTheme

class MainActivity : ComponentActivity() {

    private val vm: ShareViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Keep the screen on while sharing so the transfer is not interrupted.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (savedInstanceState == null) {
            handleShareIntent(intent)
            prepareQrScanner()
        }
        setContent {
            LocalShareTheme {
                AppScreen(vm)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShareIntent(intent)
    }

    /**
     * Play services otherwise downloads the scanner on the first scan, which fails on an offline hotspot.
     * If this fails too, the user can still connect by typing the address and code.
     */
    private fun prepareQrScanner() {
        ModuleInstall.getClient(this).installModules(
            ModuleInstallRequest.newBuilder().addApi(GmsBarcodeScanning.getClient(this)).build(),
        )
    }

    /** Files shared into this app from Gallery, Files, etc. */
    private fun handleShareIntent(intent: Intent?) {
        intent ?: return
        val uris: List<Uri> = when (intent.action) {
            Intent.ACTION_SEND ->
                listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))

            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()

            else -> emptyList()
        }
        val fromClip = intent.clipData?.let { clip -> (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri } }.orEmpty()
        val all = (uris + fromClip).distinct()
        if (all.isNotEmpty()) vm.addOutgoing(all)
    }
}
