package eu.cleargallery.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** What the user is told about something that was done. [undo] says that it can be taken back. */
sealed interface Message {
    val undo: Boolean
}

/**
 * Shows one message at a time. [say] shows it and returns whether the user asked to undo. All of it
 * runs on the thread of [scope], the main thread.
 */
class Messenger(private val scope: CoroutineScope, private val say: suspend (Message) -> Boolean) {
    private var showing: Job? = null
    private var told: Message? = null

    /** Shows [message] in place of the one before and runs [onUndo] if the user asks for it. */
    fun tell(message: Message, onUndo: () -> Unit = {}) {
        showing?.cancel()
        told = message
        showing = scope.launch {
            if (say(message) && message.undo) onUndo()
        }
    }

    /** Takes away a message that offers to undo, if it is one [of] those meant. Others stay. */
    fun dropUndo(of: (Message) -> Boolean = { true }) {
        if (told?.let { it.undo && of(it) } == true) showing?.cancel()
    }
}
