package com.minimal.ailauncher.google

import android.util.Base64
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

    suspend fun sendGmail(accessToken: String, to: String, subject: String, bodyText: String): String =
        withContext(Dispatchers.IO) {
            val rawEmail = "To: $to\r\nSubject: $subject\r\nContent-Type: text/plain; charset=\"UTF-8\"\r\n\r\n$bodyText"
            val encoded = Base64.encodeToString(
                rawEmail.toByteArray(Charsets.UTF_8),
                Base64.URL_SAFE or Base64.NO_WRAP
            )
            val jsonBody = JSONObject().put("raw", encoded)
            val url = "https://gmail.googleapis.com/gmail/v1/users/me/messages/send"
            val resp = postJson(url, accessToken, jsonBody)
                ?: return@withContext "Failed to send email via Gmail."
            "Email sent to $to (id: ${resp.optString("id")})."
        }

    suspend fun readSheet(accessToken: String, spreadsheetId: String, range: String): String =
        withContext(Dispatchers.IO) {
            val encodedRange = URLEncoder.encode(range, "UTF-8")
            val url = "https://sheets.googleapis.com/v4/spreadsheets/$spreadsheetId/values/$encodedRange"
            val json = getJson(url, accessToken)
                ?: return@withContext "Failed to read Google Sheet '$spreadsheetId'."
            val values = json.optJSONArray("values") ?: return@withContext "Sheet range '$range' is empty."
            values.toString()
        }

    suspend fun appendSheet(
        accessToken: String,
        spreadsheetId: String,
        range: String,
        rowValues: List<String>
    ): String = withContext(Dispatchers.IO) {
        val encodedRange = URLEncoder.encode(range, "UTF-8")
        val url = "https://sheets.googleapis.com/v4/spreadsheets/$spreadsheetId/values/$encodedRange:append?valueInputOption=USER_ENTERED"
        val body = JSONObject().put(
            "values",
            JSONArray().put(JSONArray(rowValues))
        )
        val resp = postJson(url, accessToken, body)
            ?: return@withContext "Failed to append row to Google Sheet."
        "Appended ${rowValues.size} cells to '$range' (${resp.optString("spreadsheetId", spreadsheetId)})."
    }

    suspend fun readDoc(accessToken: String, documentId: String): String =
        withContext(Dispatchers.IO) {
            val url = "https://docs.googleapis.com/v1/documents/$documentId"
            val json = getJson(url, accessToken)
                ?: return@withContext "Failed to read Google Doc '$documentId'."
            val title = json.optString("title", "Untitled")
            val contentArr = json.optJSONObject("body")?.optJSONArray("content") ?: JSONArray()
            val text = StringBuilder()
            for (i in 0 until contentArr.length()) {
                val elem = contentArr.optJSONObject(i) ?: continue
                val para = elem.optJSONObject("paragraph")?.optJSONArray("elements") ?: continue
                for (j in 0 until para.length()) {
                    val run = para.optJSONObject(j)?.optJSONObject("textRun") ?: continue
                    text.append(run.optString("content"))
                }
            }
            "Title: $title\n${text.toString().take(4000)}"
        }

    suspend fun createDoc(accessToken: String, title: String, initialText: String): String =
        withContext(Dispatchers.IO) {
            val createUrl = "https://docs.googleapis.com/v1/documents"
            val doc = postJson(createUrl, accessToken, JSONObject().put("title", title))
                ?: return@withContext "Failed to create Google Doc."
            val docId = doc.optString("documentId")
            if (initialText.isNotBlank() && docId.isNotBlank()) {
                val batchUrl = "https://docs.googleapis.com/v1/documents/$docId:batchUpdate"
                val requests = JSONArray().put(
                    JSONObject().put(
                        "insertText",
                        JSONObject()
                            .put("location", JSONObject().put("index", 1))
                            .put("text", initialText)
                    )
                )
                postJson(batchUrl, accessToken, JSONObject().put("requests", requests))
            }
            "Created Google Doc '$title' (id: $docId)."
        }

    suspend fun searchContacts(accessToken: String, query: String): String =
        withContext(Dispatchers.IO) {
            val encodedQ = URLEncoder.encode(query, "UTF-8")
            val url = "https://people.googleapis.com/v1/people:searchContacts?query=$encodedQ&readMask=names,emailAddresses,phoneNumbers&pageSize=8"
            val json = getJson(url, accessToken)
                ?: return@withContext "Failed to search Google Contacts."
            val results = json.optJSONArray("results") ?: return@withContext "No contacts found for \"$query\"."
            if (results.length() == 0) return@withContext "No contacts found for \"$query\"."

            val out = JSONArray()
            for (i in 0 until results.length()) {
                val person = results.getJSONObject(i).optJSONObject("person") ?: continue
                val name = person.optJSONArray("names")?.optJSONObject(0)?.optString("displayName") ?: ""
                val email = person.optJSONArray("emailAddresses")?.optJSONObject(0)?.optString("value") ?: ""
                val phone = person.optJSONArray("phoneNumbers")?.optJSONObject(0)?.optString("value") ?: ""
                out.put(JSONObject().apply {
                    put("name", name)
                    put("email", email)
                    put("phone", phone)
                })
            }
            out.toString()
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
