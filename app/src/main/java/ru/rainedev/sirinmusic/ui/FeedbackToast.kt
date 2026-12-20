package ru.rainedev.sirinmusic.ui

import android.content.Context
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import ru.rainedev.sirinmusic.R
import ru.rainedev.sirinmusic.isRawConnectionMessage
import ru.rainedev.sirinmusic.strings

private class ToastPresenter(private val context: Context) {
    private var current: Toast? = null
    fun show(message: String) {
        close()
        current = Toast.makeText(context, message, Toast.LENGTH_LONG).also { it.show() }
    }
    fun close() { current?.cancel(); current = null }
}

private fun String.isOfflineConnectionWarning(): Boolean =
    isRawConnectionMessage() ||
        this == strings(R.string.app_view_model_21) ||
        this == strings(R.string.playback_controller_6)

@Composable
internal fun FeedbackToast(
    message: String?,
    playbackError: String?,
    offline: Boolean,
    onMessageConsumed: () -> Unit,
    onErrorConsumed: (String) -> Unit,
) {
    val context = LocalContext.current
    val presenter = remember(context) { ToastPresenter(context) }
    DisposableEffect(presenter) { onDispose { presenter.close() } }
    LaunchedEffect(message, playbackError, offline, presenter) {
        val incoming = listOfNotNull(playbackError, message)
        val messages = incoming.filterNot { offline && it.isOfflineConnectionWarning() || it.isRawConnectionMessage() }.distinct()
        if (incoming.isNotEmpty()) {
            if (messages.isNotEmpty()) presenter.show(messages.joinToString("\n"))
            if (message != null) onMessageConsumed()
            playbackError?.let(onErrorConsumed)
        }
    }
}
