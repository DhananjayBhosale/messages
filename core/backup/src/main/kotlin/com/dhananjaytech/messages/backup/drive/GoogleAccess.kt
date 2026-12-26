package com.dhananjaytech.messages.backup.drive

import android.accounts.Account
import android.app.PendingIntent
import android.content.Context
import com.dhananjaytech.messages.backup.BackupException
import com.dhananjaytech.messages.backup.BackupProblem
import com.dhananjaytech.messages.backup.BuildConfig
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Google's AuthorizationClient, with the one permission `drive.appdata`: the app sees only the hidden folder that it
 * made itself, never the user's other files. Google finds the app by its package name and signing key, so the client
 * id is not sent; it only says that the Google Cloud project exists.
 */
internal class GoogleAccess(context: Context) {
    // Not before it is needed: a phone without Google Play must still open the app.
    private val client by lazy { Identity.getAuthorizationClient(context) }

    /** [email] null = Google shows the account list. A result with a window means that the user must answer first. */
    suspend fun authorize(email: String?): AuthorizationResult {
        val request = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(SCOPE)))
        email?.let { request.setAccount(Account(it, "com.google")) }
        return client.authorize(request.build()).result()
    }

    /** Keys of this account only, whatever the user chooses meanwhile. */
    fun forAccount(email: String): DriveAccess = object : DriveAccess {
        override suspend fun token(): String {
            val result = authorize(email)
            return result.accessToken?.takeUnless { result.hasResolution() } ?: throw BackupException(BackupProblem.SIGN_IN_NEEDED)
        }

        override suspend fun forget(token: String) {
            runCatching { client.clearToken(ClearTokenRequest.builder().setToken(token).build()).result() }
        }
    }

    private suspend fun <T> Task<T>.result(): T = suspendCancellableCoroutine { wait ->
        addOnCompleteListener { task ->
            val error = task.exception
            when {
                task.isCanceled -> wait.cancel()
                error == null -> wait.resume(task.result)
                error is ApiException && error.statusCode in NETWORK -> wait.resumeWithException(BackupException(BackupProblem.NO_NETWORK, cause = error))
                else -> wait.resumeWithException(BackupException(BackupProblem.SIGN_IN_NEEDED, cause = error))
            }
        }
    }

    companion object {
        const val SCOPE = "https://www.googleapis.com/auth/drive.appdata"
        val isSetUp: Boolean get() = BuildConfig.DRIVE_CLIENT_ID.isNotEmpty()
        private val NETWORK = setOf(CommonStatusCodes.NETWORK_ERROR, CommonStatusCodes.TIMEOUT)
    }
}

/** What the sign-in window hands back to the app. */
internal sealed interface SignInStep {
    data class Ask(val window: PendingIntent) : SignInStep
    data object Done : SignInStep
}
