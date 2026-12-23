package eu.cleargallery.app

import android.app.Application
import android.app.ComponentCaller
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Process
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import eu.cleargallery.app.core.Kind
import eu.cleargallery.app.ui.BAR
import eu.cleargallery.app.ui.BAR_HEIGHT
import eu.cleargallery.app.ui.BarImage
import eu.cleargallery.app.ui.PageMedia
import eu.cleargallery.app.ui.PhotoPage
import eu.cleargallery.app.ui.SystemBars
import eu.cleargallery.app.ui.VideoPage
import eu.cleargallery.app.ui.VideoPlayback
import eu.cleargallery.app.ui.kindOf
import eu.cleargallery.app.ui.theme.ClearGalleryTheme
import java.io.FileNotFoundException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val TAG = "OpenActivity"

private const val URI = "uri"
private const val TYPE = "type"

/** How long the other app may take to hand over the file. It may have to fetch it from a server first. */
private const val ANSWER_MS = 30_000L

/** What is there sooner shows no sign of loading, which would only flash. */
private const val PATIENCE_MS = 500L

/**
 * Shows one photo or video another app hands over, and nothing else: neither the library nor the
 * permission for it is touched. Any app can start this, so what it sends is not trusted, see [mayRead].
 */
class OpenActivity : ComponentActivity() {
    private val model: OpenViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // After turning the phone, or after the process was ended, the model knows better: this
        // intent can be older than the file on screen.
        if (!model.hasFile) open(intent, if (Build.VERSION.SDK_INT >= 35) initialCaller else null)
        setContent {
            ClearGalleryTheme { OpenScreen(model, onBack = ::finish) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        open(intent, if (Build.VERSION.SDK_INT >= 35) currentCaller else null)
    }

    override fun onStop() {
        super.onStop()
        // Turning the phone also stops the activity; the video goes on then.
        if (!isChangingConfigurations) model.video.pause()
    }

    private fun open(intent: Intent, sender: ComponentCaller?) {
        val uri = intent.data?.takeIf { it.scheme == "content" && mayRead(it, intent, sender) }
        model.open(uri, intent.type)
    }

    /**
     * Whether the sender may read [uri] itself. The gallery may read all photos, and must not lend
     * that to an app that may not. [sender] is null before Android 15, which does not tell.
     */
    private fun mayRead(uri: Uri, intent: Intent, sender: ComponentCaller?): Boolean {
        val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
        return mayShow(
            // Only counts what was granted for this very address, not the gallery's own permission.
            granted = isGranted { checkUriPermission(uri, Process.myPid(), Process.myUid(), read) },
            senderCouldRead = if (Build.VERSION.SDK_INT >= 35 && sender != null) {
                isGranted { sender.checkContentUriPermission(uri, read) }
            } else {
                null
            },
            claimsGrant = intent.flags and read != 0,
        )
    }

    /** An address nobody can make sense of throws. */
    private inline fun isGranted(check: () -> Int): Boolean = try {
        check() == PackageManager.PERMISSION_GRANTED
    } catch (e: RuntimeException) {
        Log.w(TAG, "The right to read cannot be checked: ${e.javaClass.simpleName}")
        false
    }
}

/**
 * Whether a file may be shown. [granted] is a grant Android has recorded. It records none for what the
 * gallery may read anyway, so then it depends on whether the sender could read the file itself. Where
 * Android does not tell ([senderCouldRead] is null), the sender must at least have sent a grant along:
 * [claimsGrant]. That is only its word, but nothing of the file ever gets back to it.
 */
internal fun mayShow(granted: Boolean, senderCouldRead: Boolean?, claimsGrant: Boolean): Boolean =
    granted || (senderCouldRead ?: claimsGrant)

/**
 * The kind of a file of another app, null if it has none that can be shown, does not [open], or if the
 * other app does not answer. [sentType] is what the sender calls it, for a provider that does not know.
 */
internal suspend fun openedKind(
    sentType: String?,
    getType: suspend () -> String?,
    open: suspend () -> Unit,
    io: CoroutineDispatcher,
    onFailure: (Exception) -> Unit,
): Kind? {
    // On its own: a call into an app that hangs cannot be cancelled, only be left behind.
    val answer = CoroutineScope(io).async {
        val type = try {
            getType()
        } catch (e: Exception) {
            onFailure(e)
            null
        }
        val kind = kindOf(type) ?: kindOf(sentType) ?: return@async null
        try {
            open()
            kind
        } catch (e: Exception) {
            onFailure(e)
            null
        }
    }
    return try {
        withTimeoutOrNull(ANSWER_MS) { answer.await() }
    } finally {
        answer.cancel()
    }
}

/** What [OpenActivity] shows. */
sealed interface Opened {
    data object Loading : Opened
    data object Failed : Opened
    class Shown(val media: PageMedia, val kind: Kind) : Opened
}

/** Keeps the file and its video while the phone is turned, and the file also when the process is ended. */
class OpenViewModel(
    application: Application,
    private val saved: SavedStateHandle,
) : AndroidViewModel(application) {
    private val resolver = application.contentResolver
    val video = VideoPlayback(application)

    var opened by mutableStateOf<Opened>(Opened.Loading)
        private set

    /** Whether a file was handed over, also one that must not be shown. */
    val hasFile: Boolean get() = URI in saved

    private var loading: Job? = null

    /** Counts the files, so that each is a page of its own, also the same one sent again. */
    private var count = 0L

    init {
        if (hasFile) load()
    }

    /** Shows the file at [uri] in place of the one before. Null stands for one that must not be shown. */
    fun open(uri: Uri?, type: String?) {
        saved[TYPE] = type
        saved[URI] = uri
        load()
    }

    private fun load() {
        loading?.cancel()
        video.release()
        val uri: Uri? = saved[URI]
        val sentType: String? = saved[TYPE]
        if (uri == null) {
            opened = Opened.Failed
            return
        }
        opened = Opened.Loading
        val id = ++count
        loading = viewModelScope.launch {
            val signal = CancellationSignal()
            val kind = try {
                openedKind(
                    sentType,
                    getType = { resolver.getType(uri) },
                    open = {
                        val file = resolver.openAssetFileDescriptor(uri, "r", signal)
                        (file ?: throw FileNotFoundException()).close()
                    },
                    io = Dispatchers.IO,
                    // Neither the address nor the message, which can hold the name of the file.
                    onFailure = { Log.w(TAG, "A file cannot be read: ${it.javaClass.simpleName}") },
                )
            } finally {
                signal.cancel()
            }
            opened = if (kind == null) Opened.Failed else Opened.Shown(PageMedia(id, uri, 0, null), kind)
        }
    }

    override fun onCleared() = video.release()
}

/** The photo or video on black, with only the way back above it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OpenScreen(model: OpenViewModel, onBack: () -> Unit) {
    val opened = model.opened
    val shown = opened as? Opened.Shown
    var barHidden by rememberSaveable(shown?.media?.id) { mutableStateOf(false) }
    // Without a picture there is nothing to tap to get the bar back.
    val bar = shown == null || !barHidden
    SystemBars(visible = bar)

    // The bar keeps its room also while the system hides its own, so nothing jumps.
    val safe = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)
    val belowBar = safe.add(WindowInsets(top = BAR_HEIGHT))

    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        when (opened) {
            Opened.Loading -> Loading()

            Opened.Failed -> Text(
                stringResource(R.string.file_error),
                color = Color.White,
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
                modifier = Modifier.windowInsetsPadding(belowBar).padding(32.dp),
            )

            is Opened.Shown -> key(opened.media.id) {
                val toggle = { barHidden = !barHidden }
                when (opened.kind) {
                    Kind.PHOTO ->
                        PhotoPage(opened.media, away = false, stringResource(R.string.kind_photo), toggle)
                    Kind.VIDEO ->
                        VideoPage(opened.media, model.video, bar, belowBar, stringResource(R.string.kind_video), toggle)
                }
            }
        }
        if (bar) {
            Row(
                Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .background(BAR)
                    .windowInsetsPadding(safe.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                    .heightIn(min = BAR_HEIGHT)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) { BarImage(R.drawable.ic_back, stringResource(R.string.back)) }
            }
        }
    }
}

@Composable
private fun Loading() {
    var late by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(PATIENCE_MS)
        late = true
    }
    if (!late) return
    val label = stringResource(R.string.loading)
    CircularProgressIndicator(color = Color.White, modifier = Modifier.semantics { contentDescription = label })
}
