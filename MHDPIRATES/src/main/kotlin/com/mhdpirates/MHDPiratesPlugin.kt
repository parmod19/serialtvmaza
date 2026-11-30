package com.mhdpirates

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class MHDPiratesPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(MHDPiratesProvider())
    }
}
