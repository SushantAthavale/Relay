package com.example.agent

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

// TODO: your deployed backend URL and shared app token (NOT the Anthropic key).
const val BASE_URL = "https://your-worker.workers.dev"
const val APP_TOKEN = "change-me"

object ClaudeClient {
    private fun post(path: String, body: JSONObject): JSONObject {
        // Privacy by default: nothing leaves the device until the user configures their own backend.
        check(!BASE_URL.contains("your-worker") && APP_TOKEN != "change-me") { "Cloud AI is not configured" }
        val url = URL(BASE_URL + path)
        require(url.protocol == "https") { "HTTPS required" }
        val c = url.openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.doOutput = true
            c.connectTimeout = 5000; c.readTimeout = 10000
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("Authorization", "Bearer $APP_TOKEN")
            c.outputStream.use { it.write(body.toString().toByteArray()) }
            return JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        } finally {
            c.disconnect()
        }
    }

    /** Returns "important", "routine" or "spam". Recent user-labeled [examplesJson] steer the model.
     *  Defaults to "important" so a bad response never silently drops a real message. */
    fun classify(text: String, examplesJson: String = "[]"): String =
        post("/classify", JSONObject().put("text", text).put("examples", JSONArray(examplesJson)))
            .optString("label", "important")

    fun summarize(eventsJson: String): String =
        post("/summary", JSONObject().put("events", redact(JSONArray(eventsJson)))).optString("summary", "")

    /** Replaces caller numbers with local aliases before any event leaves the device. */
    private fun redact(events: JSONArray): JSONArray {
        val aliases = HashMap<String, String>()
        val out = JSONArray()
        for (i in 0 until events.length()) {
            val e = events.getJSONObject(i)
            val n = e.optString("number")
            if (n.isNotEmpty()) e.put("number", aliases.getOrPut(n) { "caller${aliases.size + 1}" })
            out.put(e)
        }
        return out
    }
}
