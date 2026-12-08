package com.serialtvmaza

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin
import org.json.JSONArray
import org.json.JSONObject

@CloudstreamPlugin
class AvengersIPTVPlugin : Plugin() {
    private val prefsName = "avengers_iptv_saved_shows"
    private val savedKey = "shows"

    private fun readSaved(context: Context): List<Pair<String, String>> {
        val raw = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            .getString(savedKey, "[]") ?: "[]"
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val name = item.optString("name").trim()
                val id = item.optString("id").trim()
                if (name.isBlank() || id.isBlank()) null else name to id
            }
        }.getOrDefault(emptyList())
    }

    private fun writeSaved(context: Context, shows: List<Pair<String, String>>) {
        val array = JSONArray()
        shows.distinctBy { it.second }.forEach { (name, id) ->
            array.put(JSONObject().put("name", name).put("id", id))
        }
        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            .edit().putString(savedKey, array.toString()).apply()
    }

    override fun load(context: Context) {
        registerMainAPI(AvengersIPTV(
            savedShows = { readSaved(context) },
            copyContentId = { id ->
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("Content ID", id))
                Toast.makeText(context, "Content ID copied: $id", Toast.LENGTH_SHORT).show()
            }
        ))
        openSettings = { settingsContext ->
            val current = readSaved(settingsContext)
            val labels = current.map { "${it.first}  (ID: ${it.second})" }.toTypedArray()
            AlertDialog.Builder(settingsContext)
                .setTitle("Avengers IPTV — Saved Shows")
                .setItems(labels) { _, which ->
                    val selected = current[which]
                    AlertDialog.Builder(settingsContext)
                        .setTitle("Remove ${selected.first}?")
                        .setMessage("Sirf saved list se remove hoga. Show delete nahi hoga.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Remove") { _, _ ->
                            writeSaved(settingsContext, readSaved(settingsContext).filterNot { it.second == selected.second })
                            Toast.makeText(settingsContext, "Show removed", Toast.LENGTH_SHORT).show()
                        }.show()
                }
                .setPositiveButton("Add Show") { _, _ ->
                    val nameInput = EditText(settingsContext).apply { hint = "Show name" }
                    val idInput = EditText(settingsContext).apply { hint = "Show ID (content_id)" }
                    val layout = LinearLayout(settingsContext).apply {
                        orientation = LinearLayout.VERTICAL
                        val pad = (20 * resources.displayMetrics.density).toInt()
                        setPadding(pad, pad / 2, pad, 0)
                        addView(nameInput)
                        addView(idInput)
                    }
                    AlertDialog.Builder(settingsContext)
                        .setTitle("Save a show")
                        .setView(layout)
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Save") { _, _ ->
                            val name = nameInput.text.toString().trim()
                            val id = idInput.text.toString().trim()
                            if (name.isNotBlank() && id.matches(Regex("[A-Za-z0-9_-]+"))) {
                                writeSaved(settingsContext, readSaved(settingsContext) + (name to id))
                                Toast.makeText(settingsContext, "Show saved", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(settingsContext, "Valid name aur show ID enter karein", Toast.LENGTH_LONG).show()
                            }
                        }.show()
                }
                .setNegativeButton("Close", null)
                .show()
        }
    }
}
