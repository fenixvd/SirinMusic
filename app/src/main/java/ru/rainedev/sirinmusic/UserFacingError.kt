package ru.rainedev.sirinmusic

import ru.rainedev.sirinmusic.data.ApiException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

private val connectionHints = listOf(
    "failed to connect",
    "unable to resolve host",
    "network is unreachable",
    "connection refused",
    "connection reset",
    "software caused connection abort",
    "timeout",
    "timed out",
    "econnrefused",
    "enetunreach",
    "ehostunreach",
)

/** True for transport failures whose raw OkHttp/Java text should never reach the UI. */
fun Throwable.isConnectionFailure(): Boolean {
    var current: Throwable? = this
    while (current != null) {
        when (current) {
            is UnknownHostException, is ConnectException, is SocketTimeoutException,
            is NoRouteToHostException, is SocketException, is InterruptedIOException,
            -> return true
            is ApiException -> return false
            is IOException -> return true
        }
        val message = current.message.orEmpty()
        if (connectionHints.any { message.contains(it, ignoreCase = true) }) return true
        current = current.cause
    }
    return false
}

fun Throwable.looksLikeRawConnectionMessage(): Boolean {
    val text = message.orEmpty()
    return isConnectionFailure() || connectionHints.any { text.contains(it, ignoreCase = true) }
}

/** Localized, non-technical text for toasts and inline errors. */
fun Throwable.userMessage(fallback: Int = R.string.account_activity_2): String {
    if (isConnectionFailure()) return strings(R.string.app_view_model_21)
    val text = message?.trim().orEmpty()
    if (text.isEmpty() || looksLikeRawConnectionMessage()) return strings(fallback)
    return text
}

fun String.isRawConnectionMessage(): Boolean =
    connectionHints.any { contains(it, ignoreCase = true) }
