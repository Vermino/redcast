package com.oak404.redcast.sync

import org.json.JSONObject

/** What a test clip's track should do, and what the person said about it last time. */
data class ClipNote(val expect: String, val earlier: String)

/**
 * Notes for the Toy test clips, written by hand in [ASSET]:
 * `{"<gif id>": {"expect": "...", "earlier": "..."}}`. Shown in the dev overlay so a test session
 * needs nothing but the phone.
 */
class ClipNotes(private val load: () -> String?) {

    private val notes: Map<String, ClipNote> by lazy { runCatching { parse(load().orEmpty()) }.getOrDefault(emptyMap()) }

    operator fun get(id: String): ClipNote? = notes[id]

    companion object {
        const val ASSET = "vibenotes.json"

        fun parse(text: String): Map<String, ClipNote> {
            if (text.isBlank()) return emptyMap()
            val json = JSONObject(text)
            return json.keys().asSequence().associateWith { id ->
                val note = json.getJSONObject(id)
                ClipNote(note.optString("expect"), note.optString("earlier"))
            }
        }
    }
}
