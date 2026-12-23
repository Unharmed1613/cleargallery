package eu.cleargallery.app.ui

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.util.Log
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import eu.cleargallery.app.R
import java.io.IOException
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext
import me.saket.telephoto.subsamplingimage.SubSamplingImage
import me.saket.telephoto.subsamplingimage.SubSamplingImageErrorReporter
import me.saket.telephoto.subsamplingimage.SubSamplingImageSource
import me.saket.telephoto.subsamplingimage.internal.ImageRegionDecoder
import me.saket.telephoto.subsamplingimage.rememberSubSamplingImageState
import me.saket.telephoto.zoomable.ZoomableContentLocation
import me.saket.telephoto.zoomable.ZoomableState
import me.saket.telephoto.zoomable.rememberZoomableState
import me.saket.telephoto.zoomable.zoomable

private const val TAG = "PhotoPage"

/** No side of a photo that has to be decoded as a whole is longer than this. */
private const val MAX_SIDE = 4096

/** A photo that zooms. Only the part on screen is decoded in full, so that any size fits in memory. */
@Composable
fun PhotoPage(media: PageMedia, away: Boolean, description: String, onTap: () -> Unit) {
    val zoomable = rememberZoomableState()
    // A page that was left starts over.
    LaunchedEffect(away) { if (away) zoomable.resetZoom(animationSpec = snap()) }

    // A file that was written again is read again.
    key(media.modifiedAt) {
        var inParts by remember { mutableStateOf(true) }
        if (inParts) {
            TiledPhoto(media, zoomable, description, onTap) { inParts = false }
        } else {
            WholePhoto(media, zoomable, description, onTap)
        }
    }
}

@Composable
private fun TiledPhoto(
    media: PageMedia,
    zoomable: ZoomableState,
    description: String,
    onTap: () -> Unit,
    onUnsupported: () -> Unit,
) {
    // Only the library has small pictures.
    val thumbnails = if (media.item != null) LocalThumbnails.current else null
    // Taken once: another preview would be another source.
    val preview = remember { media.item?.let { thumbnails?.cached(it) }?.asImageBitmap() }
    val resolver = LocalContext.current.contentResolver
    val failed by rememberUpdatedState(onUnsupported)
    val source = remember {
        val file = if (media.item != null) {
            SubSamplingImageSource.contentUri(media.uri, preview)
        } else {
            ForeignSource { foreignBytes(resolver, media.uri) }
        }
        GuardedSource(file) {
            Log.w(TAG, "A part of item ${media.id} cannot be read: ${it.javaClass.simpleName}")
            failed()
        }
    }
    val errors = remember {
        object : SubSamplingImageErrorReporter {
            override fun onImageLoadingFailed(e: IOException, imageSource: SubSamplingImageSource) {
                Log.w(TAG, "Item ${media.id} cannot be read in parts: ${(e.cause ?: e).javaClass.simpleName}")
                failed()
            }
        }
    }
    val image = rememberSubSamplingImageState(source, zoomable, errorReporter = errors)

    Box(Modifier.fillMaxSize()) {
        if (preview == null && !image.isImageDisplayed) Still(media)
        SubSamplingImage(
            state = image,
            contentDescription = description,
            modifier = Modifier.fillMaxSize().zoomable(zoomable, onClick = { onTap() }),
        )
    }
}

/**
 * A source whose failures reach the page instead of ending the app, see [guarded]. The decoder it
 * wraps still reads the file, and its orientation, through [source] itself.
 */
private class GuardedSource(
    private val source: SubSamplingImageSource,
    private val onTileFailure: (Throwable) -> Unit,
) : SubSamplingImageSource by source {
    override suspend fun decoder() = source.decoder().guarded(Dispatchers.Main.immediate, onTileFailure)
}

/**
 * Telephoto only handles an [IOException] while a file is opened, and nothing at all while a part of
 * it is decoded: a damaged photo would end the app. This turns every failure to open into an
 * [IOException]. A part that fails is reported to [onTileFailure] on [main] and then never arrives,
 * since there is nothing to draw for it; whoever takes over the page cancels the wait.
 */
internal fun ImageRegionDecoder.Factory.guarded(
    main: CoroutineContext,
    onTileFailure: (Throwable) -> Unit,
): ImageRegionDecoder.Factory {
    suspend fun fail(failure: Throwable): Nothing {
        withContext(main) { onTileFailure(failure) }
        awaitCancellation()
    }
    return ImageRegionDecoder.Factory { params ->
        val decoder = try {
            create(params)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException(e)
        } catch (e: OutOfMemoryError) {
            throw IOException(e)
        }
        object : ImageRegionDecoder by decoder {
            override suspend fun decodeRegion(region: IntRect, sampleSize: Int) = try {
                decoder.decodeRegion(region, sampleSize)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(e)
            } catch (e: OutOfMemoryError) {
                fail(e)
            }
        }
    }
}

private class Decoded(val bitmap: Bitmap?)

/** For what cannot be read in parts, such as a GIF, and for broken files. */
@Composable
private fun WholePhoto(
    media: PageMedia,
    zoomable: ZoomableState,
    description: String,
    onTap: () -> Unit,
) {
    val resolver = LocalContext.current.contentResolver
    val decoded by produceState<Decoded?>(null) {
        val reads = if (media.item != null) Dispatchers.IO else ForeignReads
        value = Decoded(withContext(reads) { decode(resolver, media) })
    }
    val bitmap = decoded?.bitmap
    if (bitmap != null) {
        LaunchedEffect(bitmap) {
            val size = Size(bitmap.width.toFloat(), bitmap.height.toFloat())
            zoomable.setContentLocation(ZoomableContentLocation.scaledInsideAndCenterAligned(size))
        }
        Box(Modifier.fillMaxSize().zoomable(zoomable, onClick = { onTap() })) {
            Image(bitmap.asImageBitmap(), description, Modifier.fillMaxSize(), contentScale = ContentScale.Inside)
        }
        return
    }
    Box(
        Modifier.fillMaxSize().clickable(interactionSource = null, indication = null, onClick = onTap),
        contentAlignment = Alignment.Center,
    ) {
        if (decoded == null) {
            Still(media)
        } else {
            Column(
                Modifier.padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                BarImage(R.drawable.ic_photo, null)
                Text(
                    stringResource(R.string.photo_error),
                    color = Color.White,
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { contentDescription = description },
                )
            }
        }
    }
}

/** The small picture until the large one is there. A file of another app has none and stays black. */
@Composable
private fun Still(media: PageMedia) {
    val item = media.item ?: return
    val bitmap = thumbnail(item, STILL_PX) ?: return
    Image(bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
}

/** The whole picture, at most [MAX_SIDE] long. Null if the file is broken, gone or too much. */
private fun decode(resolver: ContentResolver, media: PageMedia): Bitmap? = try {
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, media.uri)) { decoder, info, _ ->
        val side = maxOf(info.size.width, info.size.height)
        if (side > MAX_SIDE) decoder.setTargetSampleSize((side + MAX_SIDE - 1) / MAX_SIDE)
    }
} catch (e: Exception) {
    Log.w(TAG, "Item ${media.id} cannot be decoded: ${e.javaClass.simpleName}")
    null
} catch (e: OutOfMemoryError) {
    Log.w(TAG, "Item ${media.id} is too large to decode")
    null
}
