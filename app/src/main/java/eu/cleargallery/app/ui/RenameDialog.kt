package eu.cleargallery.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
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
        onConfirm = { onRename(name.text) },
        onDismiss = onDismiss,
        suffix = extension,
    )
}

/**
 * Asks for a name, with the keyboard open and [problem] said while it is typed. The [suffix] stands
 * fixed behind what is typed.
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
    suffix: String = "",
) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        focus.requestFocus()
        keyboard?.show()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                val text = when (problem) {
                    NameProblem.INVALID -> stringResource(R.string.name_invalid)
                    NameProblem.TOO_LONG -> stringResource(R.string.name_too_long)
                    NameProblem.TAKEN -> stringResource(R.string.name_taken)
                    // Nobody has to be told that nothing is typed yet.
                    NameProblem.EMPTY, null -> null
                }
                OutlinedTextField(
                    value = value,
                    onValueChange = onValueChange,
                    label = { Text(stringResource(label)) },
                    suffix = suffix.takeIf { it.isNotEmpty() }?.let { { Text(it) } },
                    isError = text != null,
                    supportingText = text?.let { { Text(it) } },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { if (canConfirm) onConfirm() }),
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = canConfirm) { Text(stringResource(confirm)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
