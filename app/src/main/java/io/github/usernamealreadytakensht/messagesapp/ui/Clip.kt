package io.github.usernamealreadytakensht.messagesapp.ui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.widget.Toast
import io.github.usernamealreadytakensht.messagesapp.R

/**
 * What the app puts on the clipboard: marked as private, so that the phone does not show it
 * nor keep it in a history, and taken off again a minute later. Since the phone then shows
 * nothing of what was copied, the app says that it was.
 */
internal object Clip {
    private const val LABEL = "text"
    private const val CLEAR_MS = 60_000L
    private val handler = Handler(Looper.getMainLooper())
    private var clearing: Runnable? = null

    fun copy(context: Context, text: String) {
        val app = context.applicationContext
        val board = app.getSystemService(ClipboardManager::class.java) ?: return
        val clip = ClipData.newPlainText(LABEL, text)
        clip.description.extras = PersistableBundle().apply {
            putBoolean(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) ClipDescription.EXTRA_IS_SENSITIVE
                else "android.content.extra.IS_SENSITIVE",
                true,
            )
        }
        board.setPrimaryClip(clip)
        Toast.makeText(app, R.string.copied, Toast.LENGTH_SHORT).show()

        clearing?.let(handler::removeCallbacks)
        clearing = Runnable {
            try {
                // Out of sight the app cannot look at the clipboard: it is emptied all the
                // same. In sight, only if what is there is still what the app put.
                val now = board.primaryClipDescription
                if (now == null || now.label == LABEL) board.clearPrimaryClip()
            } catch (_: RuntimeException) {
            }
        }.also { handler.postDelayed(it, CLEAR_MS) }
    }
}
