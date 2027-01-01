package com.lagradost.cloudstream3.syncproviders.providers

import com.lagradost.cloudstream3.syncproviders.SyncAPI
import com.lagradost.cloudstream3.syncproviders.SyncIdName

class SimklApi : SyncAPI() {
    override val name = "Simkl"
    override val syncIdName = SyncIdName.Simkl
    override val idPrefix = "simkl"
}
