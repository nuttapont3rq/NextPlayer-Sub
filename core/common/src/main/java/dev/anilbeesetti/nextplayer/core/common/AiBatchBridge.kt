package dev.anilbeesetti.nextplayer.core.common

import android.net.Uri

/**
 * Thin bridge so the media picker (:feature:videopicker) can hand videos to the AI subtitle
 * background queue that lives in :app, without depending on it. :app sets [enqueue] at startup.
 * Stays null when the AI engine is not installed (the picker then hides nothing, it just toasts).
 */
object AiBatchBridge {
    /** Receives (video uri, display name) pairs. */
    @Volatile
    var enqueue: ((List<Pair<Uri, String>>) -> Unit)? = null
}
