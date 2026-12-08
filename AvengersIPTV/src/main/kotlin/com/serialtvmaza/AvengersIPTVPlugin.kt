package com.serialtvmaza

import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin

@CloudstreamPlugin
class AvengersIPTVPlugin : BasePlugin() {
    override fun load() {
        registerMainAPI(AvengersIPTV())
    }
}
