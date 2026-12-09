package com.localshare.app

import android.app.Application
import com.localshare.app.data.TransferStore

class LocalShareApp : Application() {
    val store: TransferStore by lazy { TransferStore(this) }
}
