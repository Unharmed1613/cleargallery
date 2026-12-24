package eu.cleargallery.app.ui

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import eu.cleargallery.app.R
import eu.cleargallery.app.core.MediaItem
import eu.cleargallery.app.core.NameProblem
import eu.cleargallery.app.core.nameProblem
import eu.cleargallery.app.core.splitName

/** What is wrong with the name [text], if anything. */
internal data class CheckedName(val text: String, val problem: NameProblem?)

/** Only what has been checked, and found fine, can become the name. */
internal fun mayRename(typed: String, checked: CheckedName?): Boolean =
    checked != null && checked.text == typed && checked.problem == null

/**
 * Asks for the new name of [item], without its extension. [problemWith] tells what is wrong with a
 * name; it is asked anew for each text, and until it has answered nothing can be confirmed.
 */
@Composable
fun RenameDialog(
    item: MediaItem,
    problemWith: suspend (String) -> NameProblem?,
    onDismiss: () -> Unit,
    onRename: (String) -> Unit,
) {
    val (base, extension) = splitName(item.name)
    var name by rememberSaveable(item.id, stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(base, TextRange(0, base.length)))
    }
    // The last answer stays here while the next one is worked out, with the text it belongs to.
    val checked by produceState<CheckedName?>(null, name.text) {
        val typed = name.text
        value = CheckedName(typed, problemWith(typed))
    }
    NameDialog(
        title = R.string.rename,
        label = R.string.detail_name,
        confirm = R.string.rename,
        value = name,
        onValueChange = { name = it },
        // What is wrong with the name itself is known at once, whether it is taken a little later.
        problem = nameProblem(name.text) ?: checked?.takeIf { it.text == name.text }?.problem,
        canConfirm = mayRename(name.text, checked),
        // Asked of the text as it is now, which can be newer than what is on screen.
        onConfirm = { if (mayRename(name.text, checked)) onRename(name.text) },
        onDismiss = onDismiss,
        capitalization = KeyboardCapitalization.None,
        suffix = extension,
    )
}

/**
 * Asks for a name, with the keyboard open and [problem] said while it is typed. The [suffix] stands
 * fixed behind what is typed. [canConfirm] is for the look of the button: a tap or the keyboard can be
 * faster than the screen, so [onConfirm] has to look at the name again.
 *
 * Not an AlertDialog: Android moves the window of one only as far up as the cursor needs, which leaves
 * the buttons under the keyboard on a turned phone. This window fills the screen and keeps what it
 * shows clear of the keyboard itself.
 */
@Composable
internal fun NameDialog(
    title: Int,
    label: Int,
    confirm: Int,
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    problem: NameProblem?,
    canConfirm: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    capitalization: KeyboardCapitalization,
    suffix: String = "",
) {
    val name = stringResource(title)
    val window = LocalWindowInfo.current.containerDpSize
    val flat = isFlat(window.width.value, window.height.value)
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            // The window is as large as the screen, so a tap beside the dialog is one in the window.
            Box(Modifier.matchParentSize().pointerInput(onDismiss) { detectTapGestures { onDismiss() } })
            Surface(
                modifier = Modifier
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(horizontal = 24.dp)
                    .widthIn(max = if (flat) 720.dp else 400.dp)
                    .semantics { paneTitle = name },
                shape = AlertDialogDefaults.shape,
                color = AlertDialogDefaults.containerColor,
                tonalElevation = AlertDialogDefaults.TonalElevation,
            ) {
                val field: @Composable (Modifier) -> Unit = { modifier ->
                    // A flat window has no room for the floating label, the error needs it.
                    NameField(label, !flat, value, onValueChange, problem, onConfirm, capitalization, suffix, modifier)
                }
                val buttons: @Composable () -> Unit = {
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
                    TextButton(onClick = onConfirm, enabled = canConfirm) { Text(stringResource(confirm)) }
                }
                if (flat) {
                    // Above the keyboard there is room for one row. The button says what it is about.
                    Row(
                        Modifier.padding(start = 24.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        field(Modifier.weight(1f))
                        buttons()
                    }
                } else {
                    Column(Modifier.padding(24.dp)) {
                        Text(
                            name,
                            color = AlertDialogDefaults.titleContentColor,
                            style = MaterialTheme.typography.headlineSmall,
                            modifier = Modifier.padding(bottom = 16.dp).semantics { heading() },
                        )
                        // Gives way to the buttons if there is little room.
                        field(Modifier.weight(1f, fill = false))
                        FlowRow(
                            Modifier.align(Alignment.End).padding(top = 24.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        ) { buttons() }
                    }
                }
            }
        }
    }
}

/** Whether a window of this size, in dp, has too little height for a keyboard and a dialog of several rows. */
internal fun isFlat(width: Float, height: Float): Boolean = height < 480 && width >= 480

@Composable
private fun NameField(
    label: Int,
    showLabel: Boolean,
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    problem: NameProblem?,
    onDone: () -> Unit,
    capitalization: KeyboardCapitalization,
    suffix: String,
    modifier: Modifier,
) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        focus.requestFocus()
        keyboard?.show()
    }
    val text = when (problem) {
        NameProblem.INVALID -> stringResource(R.string.name_invalid)
        NameProblem.TOO_LONG -> stringResource(R.string.name_too_long)
        NameProblem.TAKEN -> stringResource(R.string.name_taken)
        // Nobody has to be told that nothing is typed yet.
        NameProblem.EMPTY, null -> null
    }
    val labelText = stringResource(label)
    val around = LocalLayoutDirection.current
    // A file name ends with its extension on the right in every language, so the field is not mirrored then.
    val direction = if (suffix.isEmpty()) around else LayoutDirection.Ltr
    CompositionLocalProvider(LocalLayoutDirection provides direction) {
        Column(modifier.verticalScroll(rememberScrollState())) {
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                label = if (showLabel) {
                    { Text(labelText) }
                } else {
                    null
                },
                // Without the label on screen, TalkBack still says what the field is for. It has to be a part of
                // its own: as text of the field Android would no longer take it for one to type in, and as a
                // hint TalkBack leaves it out once something is typed.
                prefix = if (showLabel) {
                    null
                } else {
                    { Box(Modifier.size(1.dp).semantics { this.text = AnnotatedString(labelText) }) }
                },
                suffix = suffix.takeIf { it.isNotEmpty() }?.let { { Text(it) } },
                isError = text != null,
                supportingText = text?.let {
                    {
                        CompositionLocalProvider(LocalLayoutDirection provides around) {
                            Text(it, Modifier.fillMaxWidth())
                        }
                    }
                },
                singleLine = true,
                // As the name itself is written, whatever the language of the phone.
                textStyle = LocalTextStyle.current.copy(textDirection = TextDirection.Content),
                keyboardOptions = KeyboardOptions(capitalization = capitalization, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onDone() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focus),
            )
        }
    }
}
