package eu.cleargallery.app.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import eu.cleargallery.app.R
import eu.cleargallery.app.ui.theme.LocalClearColors

/** How much of the photo library the app may read. Asked from Android each time, never stored. */
enum class Access { NONE, PARTIAL, FULL }

fun mediaAccess(context: Context): Access = accessFor(Build.VERSION.SDK_INT) {
    context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
}

/** Everything that is asked for in the one permission request. */
fun accessPermissions(): Array<String> = permissionsFor(Build.VERSION.SDK_INT)

// The newer permission names are compile-time constants, so naming them is safe on any version.
@Suppress("InlinedApi")
internal fun permissionsFor(sdk: Int): Array<String> = buildList {
    if (sdk >= Build.VERSION_CODES.TIRAMISU) {
        add(Manifest.permission.READ_MEDIA_IMAGES)
        add(Manifest.permission.READ_MEDIA_VIDEO)
    } else {
        add(Manifest.permission.READ_EXTERNAL_STORAGE)
    }
    if (sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) add(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    add(Manifest.permission.ACCESS_MEDIA_LOCATION)
}.toTypedArray()

@Suppress("InlinedApi")
internal fun accessFor(sdk: Int, granted: (String) -> Boolean): Access {
    if (sdk < Build.VERSION_CODES.TIRAMISU) {
        return if (granted(Manifest.permission.READ_EXTERNAL_STORAGE)) Access.FULL else Access.NONE
    }
    val images = granted(Manifest.permission.READ_MEDIA_IMAGES)
    val videos = granted(Manifest.permission.READ_MEDIA_VIDEO)
    val selected = sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
        granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    return when {
        images && videos -> Access.FULL
        images || videos || selected -> Access.PARTIAL
        else -> Access.NONE
    }
}

/** Android answers a request it no longer shows a dialog for faster than anybody can react. */
private const val NO_DIALOG_MS = 500L

/**
 * Whether a denied request means that Android will not ask again. A rationale that disappears means
 * the user has just denied for good. Without a rationale before or after, only the time tells a
 * dismissed first dialog from one that was never shown.
 */
internal fun isDialogBlocked(rationaleBefore: Boolean, rationaleAfter: Boolean, elapsedMs: Long): Boolean =
    !rationaleAfter && (rationaleBefore || elapsedMs < NO_DIALOG_MS)

/**
 * Whether a tap on the button that changed nothing is to open the settings instead. [unanswered] says
 * that the tap before may have shown no dialog either: on a slow phone the time alone does not tell,
 * and the button must not do nothing twice in a row.
 */
internal fun opensSettings(rationaleBefore: Boolean, rationaleAfter: Boolean, elapsedMs: Long, unanswered: Boolean): Boolean =
    !rationaleBefore && !rationaleAfter && (unanswered || isDialogBlocked(false, false, elapsedMs))

/** Lets one request through at a time: a second one would be answered at once, over Android's dialog. */
internal class OneRequest {
    private var running = false

    /** False if there is one already. */
    fun begin(): Boolean {
        if (running) return false
        running = true
        return true
    }

    fun end() {
        running = false
    }
}

/** The permissions behind the dialog. The others have no rationale of their own. */
internal fun Activity.showsRationale(): Boolean = accessPermissions()
    .filter { it != Manifest.permission.ACCESS_MEDIA_LOCATION }
    .any(::shouldShowRequestPermissionRationale)

internal fun Context.openAppSettings() {
    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
}

/** Shown while the app may not read any photo or video. */
@Composable
fun AccessScreen() {
    val activity = checkNotNull(LocalActivity.current)
    // Whether the last tap may have shown nothing, or the next one will not.
    var unanswered by rememberSaveable { mutableStateOf(false) }
    var rationaleBefore by rememberSaveable { mutableStateOf(false) }
    var askedAt by rememberSaveable { mutableLongStateOf(0L) }
    // Not saved: after a rotation or a restart the button works in any case.
    val one = remember { OneRequest() }
    // Back in front, no dialog is open any more, also if its result never came.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { one.end() }

    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        one.end()
        if (mediaAccess(activity) != Access.NONE) return@rememberLauncherForActivityResult
        val elapsed = SystemClock.elapsedRealtime() - askedAt
        val rationaleAfter = activity.showsRationale()
        // An empty result means the request was interrupted, not answered.
        val open = if (result.isEmpty()) unanswered else opensSettings(rationaleBefore, rationaleAfter, elapsed, unanswered)
        unanswered = result.isEmpty() || !rationaleAfter
        if (open) activity.openAppSettings()
    }

    AccessContent(
        onAllow = onAllow@{
            if (!one.begin()) return@onAllow
            rationaleBefore = activity.showsRationale()
            askedAt = SystemClock.elapsedRealtime()
            request.launch(accessPermissions())
        },
    )
}

@Composable
private fun AccessContent(onAllow: () -> Unit) {
    val colors = LocalClearColors.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.page)
            .safeDrawingPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 32.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = stringResource(R.string.access_title),
            color = colors.heading,
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        Spacer(Modifier.height(16.dp))
        Text(
            text = stringResource(R.string.access_text),
            color = colors.body,
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = 420.dp),
        )
        Spacer(Modifier.height(32.dp))
        Button(
            onClick = onAllow,
            colors = ButtonDefaults.buttonColors(containerColor = colors.action, contentColor = colors.onAction),
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text(stringResource(R.string.access_allow))
        }
    }
}
