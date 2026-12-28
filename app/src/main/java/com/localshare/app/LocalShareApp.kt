package com.localshare.app

import android.app.Application
import com.localshare.app.data.TransferStore
import java.util.concurrent.ConcurrentHashMap

/** Ids of files already exchanged in one sharing session. */
class SyncHistory {
    val downloaded: MutableSet<String> = ConcurrentHashMap.newKeySet()
    val uploaded: MutableSet<String> = ConcurrentHashMap.newKeySet()
}

class LocalShareApp : Application() {
    val store: TransferStore by lazy { TransferStore(this) }

    /** Keyed by session code, so reconnecting to the same session doesn't transfer everything again. */
    val syncHistory = ConcurrentHashMap<String, SyncHistory>()
}
