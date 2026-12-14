package com.minimal.ailauncher.google

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.resume

sealed interface GoogleAuthOutcome {
    data class Success(
        val accessToken: String,
        val email: String?,
        val name: String?
    ) : GoogleAuthOutcome

    data class NeedsResolution(val pendingIntent: PendingIntent) : GoogleAuthOutcome
    data class Error(val message: String) : GoogleAuthOutcome
}

/**
 * Handles Google Sign-In & OAuth2 authorization for Gmail, Calendar, Drive, and Tasks
 * via Google Play Services [Identity.getAuthorizationClient].
 */
object GoogleAuthManager {

    val WORKSPACE_SCOPES = listOf(
        Scope("openid"),
        Scope("https://www.googleapis.com/auth/userinfo.email"),
        Scope("https://www.googleapis.com/auth/userinfo.profile"),
        Scope("https://www.googleapis.com/auth/gmail.readonly"),
        Scope("https://www.googleapis.com/auth/gmail.send"),
        Scope("https://www.googleapis.com/auth/calendar"),
        Scope("https://www.googleapis.com/auth/drive.readonly"),
        Scope("https://www.googleapis.com/auth/spreadsheets"),
        Scope("https://www.googleapis.com/auth/documents"),
        Scope("https://www.googleapis.com/auth/tasks"),
        Scope("https://www.googleapis.com/auth/contacts.readonly")
    )

    suspend fun authorizeWorkspace(activity: Activity): GoogleAuthOutcome {
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(WORKSPACE_SCOPES)
            .build()

        val result: AuthorizationResult = suspendCancellableCoroutine { cont ->
            Identity.getAuthorizationClient(activity)
                .authorize(request)
                .addOnSuccessListener { authResult ->
                    if (cont.isActive) cont.resume(authResult)
                }
                .addOnFailureListener { exc ->
                    if (cont.isActive) {
                        cont.resumeWith(Result.failure(exc))
                    }
                }
        }.let { it }

        if (result.hasResolution()) {
            val pendingIntent = result.pendingIntent
            return if (pendingIntent != null) {
                GoogleAuthOutcome.NeedsResolution(pendingIntent)
            } else {
                GoogleAuthOutcome.Error("Google authorization requires user consent, but no intent was returned.")
            }
        }

        val token = result.accessToken
        if (token.isNullOrBlank()) {
            return GoogleAuthOutcome.Error("No access token returned by Google.")
        }

        val profile = fetchUserProfile(token)
        return GoogleAuthOutcome.Success(
            accessToken = token,
            email = profile.first,
            name = profile.second
        )
    }

    suspend fun handleAuthorizationIntentResult(context: Context, data: Intent?): GoogleAuthOutcome {
        return runCatching {
            val result = Identity.getAuthorizationClient(context)
                .getAuthorizationResultFromIntent(data)
            val token = result.accessToken
            if (token.isNullOrBlank()) {
                GoogleAuthOutcome.Error("Authorization cancelled or no token returned.")
            } else {
                val profile = fetchUserProfile(token)
                GoogleAuthOutcome.Success(
                    accessToken = token,
                    email = profile.first,
                    name = profile.second
                )
            }
        }.getOrElse { exc ->
            GoogleAuthOutcome.Error(exc.localizedMessage ?: "Failed to complete Google sign-in.")
        }
    }

    private suspend fun fetchUserProfile(accessToken: String): Pair<String?, String?> =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = URL("https://www.googleapis.com/oauth2/v3/userinfo")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    setRequestProperty("Authorization", "Bearer $accessToken")
                    connectTimeout = 8_000
                    readTimeout = 8_000
                }
                val code = conn.responseCode
                if (code in 200..299) {
                    val body = conn.inputStream.bufferedReader().use { it.readText() }
                    val json = JSONObject(body)
                    val email = json.optString("email").takeIf { it.isNotBlank() }
                    val name = json.optString("name").takeIf { it.isNotBlank() }
                    email to name
                } else {
                    null to null
                }
            }.getOrDefault(null to null)
        }
}
