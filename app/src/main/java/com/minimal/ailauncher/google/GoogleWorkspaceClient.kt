package com.minimal.ailauncher.google

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Lightweight REST client for Google Workspace APIs (Gmail, Calendar, Drive, Tasks)
 * used by the AI assistant's function calling tools.
 */
object GoogleWorkspaceClient {

    suspend fun searchGmail(accessToken: String, query: String, maxResults: Int = 5): String =
        withContext(Dispatchers.IO) {
            val encodedQ = URLEncoder.encode(query, "UTF-8")
            val listUrl = "https://gmail.googleapis.com/gmail/v1/users/me/messages?q=$encodedQ&maxResults=$maxResults"
            val listResp = getJson(listUrl, accessToken)
                ?: return@withContext "Failed to reach Gmail API (token may be expired; reconnect Google in Settings)."

            val messages = listResp.optJSONArray("messages") ?: return@withContext "No emails found for \"$query\"."
            if (messages.length() == 0) return@withContext "No emails found for \"$query\"."

            val results = JSONArray()
            val count = messages.length().coerceAtMost(maxResults)
            for (i in 0 until count) {
                val id = messages.getJSONObject(i).optString("id")
                val msgUrl = "https://gmail.googleapis.com/gmail/v1/users/me/messages/$id?format=metadata&metadataHeaders=Subject&metadataHeaders=From&metadataHeaders=Date"
                val msgJson = getJson(msgUrl, accessToken) ?: continue
                val headers = msgJson.optJSONObject("payload")?.optJSONArray("headers")
                var subject = ""
                var from = ""
                var date = ""
                if (headers != null) {
                    for (h in 0 until headers.length()) {
                        val header = headers.getJSONObject(h)
                        when (header.optString("name")) {
                            "Subject" -> subject = header.optString("value")
                            "From" -> from = header.optString("value")
                            "Date" -> date = header.optString("value")
                        }
                    }
                }
                results.put(JSONObject().apply {
                    put("from", from)
                    put("subject", subject)
                    put("date", date)
                    put("snippet", msgJson.optString("snippet"))
                })
            }
            results.toString()
        }

    suspend fun listCalendarEvents(accessToken: String, daysAhead: Int = 3): String =
        withContext(Dispatchers.IO) {
            val now = Instant.now()
            val end = now.plus(daysAhead.coerceIn(1, 30).toLong(), ChronoUnit.DAYS)
            val timeMin = URLEncoder.encode(now.toString(), "UTF-8")
            val timeMax = URLEncoder.encode(end.toString(), "UTF-8")
            val url = "https://www.googleapis.com/calendar/v3/calendars/primary/events" +
                "?timeMin=$timeMin&timeMax=$timeMax&singleEvents=true&orderBy=startTime&maxResults=15"
            val json = getJson(url, accessToken)
                ?: return@withContext "Failed to reach Google Calendar API (token may be expired; reconnect Google in Settings)."

            val items = json.optJSONArray("items") ?: return@withContext "No upcoming calendar events."
            if (items.length() == 0) return@withContext "No upcoming calendar events in the next $daysAhead days."

            val out = JSONArray()
            for (i in 0 until items.length()) {
                val item = items.getJSONObject(i)
                val start = item.optJSONObject("start")?.let {
                    it.optString("dateTime").ifEmpty { it.optString("date") }
                } ?: ""
                val endTime = item.optJSONObject("end")?.let {
                    it.optString("dateTime").ifEmpty { it.optString("date") }
                } ?: ""
                out.put(JSONObject().apply {
                    put("summary", item.optString("summary", "(No title)"))
                    put("start", start)
                    put("end", endTime)
                    put("location", item.optString("location", ""))
                })
            }
            out.toString()
        }

    suspend fun createCalendarEvent(
        accessToken: String,
        title: String,
        startIso: String,
        endIso: String
    ): String = withContext(Dispatchers.IO) {
        val body = JSONObject().apply {
            put("summary", title)
            put("start", JSONObject().put("dateTime", startIso))
            put("end", JSONObject().put("dateTime", endIso))
        }
        val url = "https://www.googleapis.com/calendar/v3/calendars/primary/events"
        val resp = postJson(url, accessToken, body)
            ?: return@withContext "Failed to create Calendar event."
        "Created event '${resp.optString("summary", title)}' at $startIso."
    }

    suspend fun searchDrive(accessToken: String, query: String): String =
        withContext(Dispatchers.IO) {
            val safeQ = query.replace("'", "\\'")
            val qParam = URLEncoder.encode("name contains '$safeQ' and trashed = false", "UTF-8")
            val url = "https://www.googleapis.com/drive/v3/files?q=$qParam&pageSize=8&fields=files(id,name,mimeType,modifiedTime,webViewLink)"
            val json = getJson(url, accessToken)
                ?: return@withContext "Failed to reach Google Drive API."

            val files = json.optJSONArray("files") ?: return@withContext "No Drive files found for \"$query\"."
            if (files.length() == 0) return@withContext "No Drive files found for \"$query\"."
            files.toString()
        }

    suspend fun listTasks(accessToken: String): String =
        withContext(Dispatchers.IO) {
            val url = "https://tasks.googleapis.com/tasks/v1/lists/@default/tasks?showCompleted=false&maxResults=15"
            val json = getJson(url, accessToken)
                ?: return@withContext "Failed to reach Google Tasks API."
            val items = json.optJSONArray("items") ?: return@withContext "No pending Google Tasks."
            if (items.length() == 0) return@withContext "No pending Google Tasks."

            val out = JSONArray()
            for (i in 0 until items.length()) {
                val item = items.getJSONObject(i)
                out.put(JSONObject().apply {
                    put("title", item.optString("title"))
                    put("due", item.optString("due", ""))
                    put("notes", item.optString("notes", ""))
                })
            }
            out.toString()
        }

    suspend fun createTask(accessToken: String, title: String): String =
        withContext(Dispatchers.IO) {
            val body = JSONObject().put("title", title)
            val url = "https://tasks.googleapis.com/tasks/v1/lists/@default/tasks"
            val resp = postJson(url, accessToken, body)
                ?: return@withContext "Failed to create Google Task."
            "Added task '${resp.optString("title", title)}'."
        }

    private fun getJson(urlString: String, accessToken: String): JSONObject? {
        return runCatching {
            val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("Authorization", "Bearer $accessToken")
                connectTimeout = 10_000
                readTimeout = 10_000
            }
            if (conn.responseCode in 200..299) {
                val text = conn.inputStream.bufferedReader().use { it.readText() }
                JSONObject(text)
            } else {
                null
            }
        }.getOrNull()
    }

    private fun postJson(urlString: String, accessToken: String, body: JSONObject): JSONObject? {
        return runCatching {
            val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                setRequestProperty("Authorization", "Bearer $accessToken")
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                doOutput = true
                connectTimeout = 10_000
                readTimeout = 10_000
            }
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode in 200..299) {
                val text = conn.inputStream.bufferedReader().use { it.readText() }
                JSONObject(text)
            } else {
                null
            }
        }.getOrNull()
    }
}
