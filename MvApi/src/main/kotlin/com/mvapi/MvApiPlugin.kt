package com.mvapi

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class MvApiPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(MvApiProvider())
    }
}
