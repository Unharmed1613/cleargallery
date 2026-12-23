package eu.cleargallery.app

import eu.cleargallery.app.ui.MediaAccess
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The one-time offer of the media management access, which everything passes that Android would
 * otherwise ask about. [canOffer] is false where Android has no such access.
 */
class MediaAccessGate(
    private val canOffer: Boolean,
    private val offered: suspend () -> Boolean,
    private val setOffered: suspend () -> Unit,
) {
    private val _offer = MutableStateFlow<CompletableDeferred<Boolean?>?>(null)

    /**
     * The open offer: true to open Android's page, false to go on right away, null to leave
     * everything as it is.
     */
    val offer: StateFlow<CompletableDeferred<Boolean?>?> = _offer

    // One offer at a time, whoever comes first.
    private val passing = Mutex()

    /** False if the user turned away, which leaves everything where it is. */
    suspend fun pass(access: MediaAccess): Boolean = passing.withLock {
        if (!canOffer || access.managesMedia() || offered()) return true
        setOffered()
        val answer = CompletableDeferred<Boolean?>()
        _offer.value = answer
        val allow = try {
            answer.await()
        } finally {
            _offer.value = null
        }
        if (allow == true) access.openMediaAccessSettings()
        allow != null
    }

    /** Closes an open offer as if the user had turned away. */
    fun close() {
        _offer.value?.complete(null)
    }
}
