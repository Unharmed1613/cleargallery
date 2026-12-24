package eu.cleargallery.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import androidx.annotation.PluralsRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.compose.material3.Player
import androidx.media3.ui.compose.material3.PlayerDefaults
import androidx.media3.ui.compose.material3.buttons.SeekBackButton
import androidx.media3.ui.compose.material3.buttons.SeekForwardButton
import androidx.media3.ui.compose.material3.indicator.ProgressSlider
import eu.cleargallery.app.R
import eu.cleargallery.app.ui.theme.ClearGalleryTheme
import androidx.media3.common.MediaItem as PlayerItem

private const val TAG = "VideoPlayback"

/**
 * The one player of a single view. Held by the ViewModel, so that a video goes on when the phone is turned.
 * It exists only from the tap on play until the page of its video is left.
 */
class VideoPlayback(private val context: Context) {
    var player by mutableStateOf<ExoPlayer?>(null)
        private set

    /** The video that was started, also after it failed. */
    var itemId by mutableStateOf<Long?>(null)
        private set
    var failed by mutableStateOf(false)
        private set
    var playing by mutableStateOf(false)
        private set

    // media3 still calls its list of types unstable.
    @androidx.annotation.OptIn(UnstableApi::class)
    fun play(media: PageMedia) {
        release()
        itemId = media.id
        player = ExoPlayer.Builder(context)
            // The app may not keep the phone awake; the screen stays on by itself while a video plays.
            .setWakeMode(C.WAKE_MODE_NONE)
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .apply {
                addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        playing = isPlaying
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        Log.w(TAG, "Item ${media.id} does not play: ${error.errorCodeName}")
                        // Qualified: a bare release() here would be the player's own.
                        this@VideoPlayback.release()
                        itemId = media.id
                        failed = true
                    }
                })
                // With a type, the player does not guess one from the address: one that ends like a
                // streaming playlist would end the app, since there is no player for these in it.
                setMediaItem(PlayerItem.Builder().setUri(media.uri).setMimeType(MimeTypes.VIDEO_UNKNOWN).build())
                prepare()
                play()
            }
    }

    fun pause() {
        player?.pause()
    }

    /** Ends what belongs to another item than [id]. */
    fun keepOnly(id: Long) {
        if (itemId != id) release()
    }

    fun release() {
        player?.release()
        player = null
        itemId = null
        failed = false
        playing = false
    }
}

/**
 * The still picture of a video with a play button, and the player once it was tapped. [controls] is the
 * room between the bars of the viewer.
 */
// media3 still calls its choice of control buttons unstable.
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun VideoPage(
    media: PageMedia,
    playback: VideoPlayback,
    barsVisible: Boolean,
    controls: WindowInsets,
    description: String,
    onTap: () -> Unit,
) {
    val started = playback.itemId == media.id
    val player = playback.player.takeIf { started }
    val tap = Modifier.clickable(interactionSource = null, indication = null, onClickLabel = null, onClick = onTap)
    Box(Modifier.fillMaxSize().then(tap), contentAlignment = Alignment.Center) {
        when {
            player != null -> {
                KeepScreenOn(playback.playing)
                // The viewer is black in both themes, and media3 takes its colors from the theme.
                ClearGalleryTheme(darkTheme = true) {
                    CompositionLocalProvider(LocalContentColor provides Color.White) {
                        Player(
                            player,
                            Modifier.fillMaxSize().windowInsetsPadding(controls),
                            showControls = barsVisible,
                            // There is only the one video: no buttons for a previous or next one.
                            centerControls = { playing, visible ->
                                PlayerDefaults.CenterControls(
                                    playing,
                                    visible,
                                    Modifier.align(Alignment.Center),
                                    backSecondary = {},
                                    forwardSecondary = {},
                                    // media3 1.11.2 reads out its own labels of these two with a bare "%d".
                                    // Built as PlayerDefaults builds them, so that they look the same.
                                    back = {
                                        SeekBackButton(
                                            it,
                                            Modifier.skipButton(),
                                            contentDescription = { skipLabel(R.plurals.video_skip_back, seekBackAmountMs) },
                                        )
                                    },
                                    forward = {
                                        SeekForwardButton(
                                            it,
                                            Modifier.skipButton(),
                                            contentDescription = { skipLabel(R.plurals.video_skip_forward, seekForwardAmountMs) },
                                        )
                                    },
                                )
                            },
                            // media3's time bar has no name of its own.
                            bottomControls = { playing, visible ->
                                val name = stringResource(R.string.video_position)
                                PlayerDefaults.BottomControls(
                                    playing,
                                    visible,
                                    progressSlider = { ProgressSlider(it, Modifier.semantics { contentDescription = name }) },
                                )
                            },
                        )
                    }
                }
            }

            started && playback.failed -> Text(
                stringResource(R.string.video_error),
                color = Color.White,
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(32.dp),
            )

            else -> {
                val bitmap = if (media.item != null) thumbnail(media.item, STILL_PX) else foreignStill(media)
                if (bitmap != null) {
                    Image(bitmap.asImageBitmap(), description, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                } else if (media.item == null) {
                    // There is no picture to carry the name.
                    Box(Modifier.fillMaxSize().semantics { contentDescription = description })
                }
                Box(
                    Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(Color(0x99000000))
                        .clickable(role = Role.Button) { playback.play(media) },
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        painterResource(R.drawable.ic_play),
                        contentDescription = stringResource(R.string.play_video),
                        colorFilter = ColorFilter.tint(Color.White),
                        modifier = Modifier.size(40.dp),
                    )
                }
            }
        }
    }
}

/** The picture of a video of another app, null until it is there. Reading it holds up nothing. */
@Composable
private fun foreignStill(media: PageMedia): Bitmap? {
    val resolver = LocalContext.current.contentResolver
    val bitmap by produceState<Bitmap?>(null, media.id) { value = foreignStill(resolver, media.uri, STILL_PX) }
    return bitmap
}

/** The size and background of media3's own middle sized button; its modifier for that is internal. */
@Composable
private fun Modifier.skipButton(): Modifier =
    size(50.dp).background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.8f), ButtonDefaults.shape)

/** What a skip button does, with the step the player really takes. */
@Composable
private fun skipLabel(@PluralsRes label: Int, stepMs: Long): String {
    val seconds = (stepMs / 1000).toInt()
    return pluralStringResource(label, seconds, seconds)
}

@Composable
private fun KeepScreenOn(on: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, on) {
        view.keepScreenOn = on
        onDispose { view.keepScreenOn = false }
    }
}
