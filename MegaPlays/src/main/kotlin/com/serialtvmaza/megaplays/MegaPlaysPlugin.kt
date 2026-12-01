package com.serialtvmaza.megaplays

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class MegaPlaysPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(MegaPlays())
    }
}
