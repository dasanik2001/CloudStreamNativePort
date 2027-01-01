package com.lagradost.cloudstream4.plugins

import com.lagradost.cloudstream3.DownloaderTestImpl
import org.schabi.newpipe.extractor.NewPipe

/**
 * Process-wide setup that Android does in `CommonActivity` before any extension runs.
 * Call once at desktop startup, before loading plugins.
 */
object DesktopRuntime {
    @Volatile private var initialized = false

    @Synchronized
    fun init() {
        if (initialized) return
        // YouTube and other NewPipe-based extractors fail with "downloader is null" without this.
        NewPipe.init(DownloaderTestImpl.getInstance())
        initialized = true
    }
}
