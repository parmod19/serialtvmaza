package com.serialtvmaza

import android.content.Context
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import com.lagradost.cloudstream3.plugins.Plugin
import com.lagradost.cloudstream3.network.WebViewResolver

@com.lagradost.cloudstream3.plugins.CloudstreamPlugin
class DesiTashanPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(DesiTashanProvider())

        // Turnstile requires a real, visible browser session. This settings action lets
        // the user complete the site's own challenge; it does not automate or bypass it.
        openSettings = { settingsContext ->
            val padding = (16 * settingsContext.resources.displayMetrics.density).toInt()
            val root = LinearLayout(settingsContext).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(padding, padding, padding, padding)
            }
            val address = EditText(settingsContext).apply {
                hint = "Paste a DesiTashan episode URL"
                setText("https://www.desitashan.su/")
            }
            val load = Button(settingsContext).apply { text = "Open episode for verification" }
            val browser = WebView(settingsContext).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.loadsImagesAutomatically = true
                CookieManager.getInstance().setAcceptCookie(true)
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

                // Use the actual Android WebView default UA for both the visible browser
                // and the provider's follow-up HTTP requests. Do not substitute a spoofed
                // Chrome UA: CloudStream's WebViewResolver warns that overriding its UA
                // can make Cloudflare verification fail.
                WebViewResolver.webViewUserAgent = settings.userAgentString

                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String) {
                        CookieManager.getInstance().flush()
                    }
                }
            }
            root.addView(address, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            root.addView(load, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            root.addView(browser, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (480 * settingsContext.resources.displayMetrics.density).toInt()
            ))
            load.setOnClickListener {
                val url = address.text?.toString()?.trim().orEmpty()
                if (url.startsWith("https://www.desitashan.su/")) browser.loadUrl(url)
                else address.error = "Enter a DesiTashan HTTPS episode URL"
            }
            android.app.AlertDialog.Builder(settingsContext)
                .setTitle("DesiTashan verification")
                .setMessage("Open an episode here and complete the site's verification if prompted. Keep this dialog open until the episode player area loads.")
                .setView(root)
                .setPositiveButton("Done", null)
                .setOnDismissListener { browser.destroy() }
                .show()
        }
    }
}
