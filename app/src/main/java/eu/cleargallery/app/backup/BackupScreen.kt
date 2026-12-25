package eu.cleargallery.app.backup

import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.cleargallery.app.R
import eu.cleargallery.app.ui.Access
import eu.cleargallery.app.ui.BarIcon
import eu.cleargallery.app.ui.TopRow
import eu.cleargallery.app.ui.TopTitle
import eu.cleargallery.app.ui.theme.LocalClearColors
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** What the user is choosing the content for. Kept as text while the phone is turned: SAVE, LOAD, or the name of a service. */
private const val SAVE = "save"
private const val LOAD = "load"

@Composable
fun BackupScreen(
    model: BackupViewModel,
    access: Access,
    onBack: () -> Unit,
    onSave: (photos: Boolean) -> Unit,
    onLoad: (photos: Boolean) -> Unit,
    onCloud: (Task) -> Unit,
    onConnect: (Service) -> Unit,
) {
    val colors = LocalClearColors.current
    val services by model.services.collectAsStateWithLifecycle()
    val busy by model.busy.collectAsStateWithLifecycle()
    val google by model.googleBackup.collectAsStateWithLifecycle()
    val choice by model.choice.collectAsStateWithLifecycle()
    val state by model.state.collectAsStateWithLifecycle()
    var asking by rememberSaveable { mutableStateOf<String?>(null) }
    var picked by remember { mutableStateOf<Pair<Service, RemoteFile>?>(null) }

    Scaffold(
        containerColor = colors.page,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopRow {
                IconButton(onClick = onBack) { BarIcon(R.drawable.ic_back, R.string.back) }
                TopTitle(stringResource(R.string.backup))
            }
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Body(R.string.backup_intro)
            Card {
                Title(R.string.backup_file)
                Body(R.string.backup_file_text)
                Actions {
                    Action(R.string.backup_save) { asking = SAVE }
                    Action(R.string.backup_load) { asking = LOAD }
                }
            }
            if (services.isNotEmpty()) {
                Card {
                    Title(R.string.backup_cloud)
                    Body(R.string.backup_cloud_text)
                    for (service in services) {
                        ServiceRow(
                            service,
                            busy = busy == service.service,
                            enabled = busy == null,
                            onConnect = { onConnect(service.service) },
                            onBackUp = { asking = service.service.name },
                            onRestore = { model.chooseFrom(service.service) },
                            onDisconnect = { model.disconnect(service.service) },
                        )
                    }
                }
            }
            Card {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .toggleable(google, role = Role.Switch, onValueChange = model::setGoogleBackup),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Title(R.string.google_backup, Modifier.weight(1f))
                    Switch(google, onCheckedChange = null)
                }
                Body(R.string.google_backup_text)
            }
        }
    }

    asking?.let { what ->
        ContentDialog(model, access, restores = what == LOAD, cloud = what != SAVE && what != LOAD, { asking = null }) { photos ->
            asking = null
            when (what) {
                SAVE -> onSave(photos)
                LOAD -> onLoad(photos)
                else -> onCloud(Task.ToCloud(Service.valueOf(what), photos))
            }
        }
    }
    choice?.let {
        ChoiceDialog(it, model::closeChoice) { backup ->
            model.closeChoice()
            picked = it.service to backup
        }
    }
    picked?.let { (service, backup) ->
        ContentDialog(model, access, restores = true, cloud = true, { picked = null }) { photos ->
            picked = null
            onCloud(Task.FromCloud(service, backup, photos))
        }
    }
    StateDialog(state, onBack, model::stop, model::dismiss)
}

@Composable
private fun Card(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(LocalClearColors.current.raised).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}

@Composable
private fun Title(text: Int, modifier: Modifier = Modifier) {
    Text(
        stringResource(text),
        modifier.semantics { heading() },
        color = LocalClearColors.current.heading,
        style = MaterialTheme.typography.titleMedium,
    )
}

@Composable
private fun Body(text: Int) = Body(stringResource(text))

@Composable
private fun Body(text: String) {
    Text(text, color = LocalClearColors.current.body, style = MaterialTheme.typography.bodyMedium)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Actions(content: @Composable () -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { content() }
}

@Composable
private fun Action(text: Int, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(onClick, Modifier.heightIn(min = 48.dp), enabled) { Text(stringResource(text)) }
}

@Composable
private fun ServiceRow(
    state: ServiceState,
    busy: Boolean,
    enabled: Boolean,
    onConnect: () -> Unit,
    onBackUp: () -> Unit,
    onRestore: () -> Unit,
    onDisconnect: () -> Unit,
) {
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text(state.service.title, color = LocalClearColors.current.heading, style = MaterialTheme.typography.titleSmall)
        Body(state.account ?: stringResource(R.string.cloud_not_connected))
        if (state.lastBackup > 0) {
            val flags = DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_SHOW_TIME
            Body(stringResource(R.string.cloud_last, DateUtils.formatDateTime(context, state.lastBackup, flags)))
        }
        Actions {
            when {
                busy -> CircularProgressIndicator(Modifier.padding(12.dp), color = LocalClearColors.current.mark)
                state.account == null -> Action(R.string.cloud_connect, enabled, onConnect)
                else -> {
                    Action(R.string.cloud_back_up, enabled, onBackUp)
                    Action(R.string.restore, enabled, onRestore)
                    Action(R.string.cloud_disconnect, enabled, onDisconnect)
                }
            }
        }
    }
}

/** Asks whether the photos go with it. */
@Composable
private fun ContentDialog(
    model: BackupViewModel,
    access: Access,
    restores: Boolean,
    cloud: Boolean,
    onDismiss: () -> Unit,
    onGo: (photos: Boolean) -> Unit,
) {
    val library by model.library.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var photos by rememberSaveable { mutableStateOf(false) }
    // With only some photos in sight, others would be put back although they are there.
    val possible = if (restores) access == Access.FULL else access != Access.NONE
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (restores) R.string.backup_choice_load else R.string.backup_choice_save)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                Option(R.string.backup_data_only, !photos, true) { photos = false }
                Option(R.string.backup_with_photos, photos, possible) { photos = true }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!possible) {
                        Body(R.string.restore_needs_access)
                    } else if (photos) {
                        if (restores) {
                            Body(R.string.restore_photos_note)
                        } else {
                            library?.takeIf { it.complete }?.let { list ->
                                val size = remember(list) { Formatter.formatShortFileSize(context, list.items.sumOf { it.size }) }
                                val count = pluralStringResource(R.plurals.items, list.items.size, list.items.size)
                                Body(stringResource(R.string.backup_size, count, size))
                            }
                            if (cloud) Body(R.string.backup_cloud_size)
                            if (access == Access.PARTIAL) Body(R.string.backup_partial)
                        }
                        if (cloud && remember { model.isMetered() }) Body(R.string.backup_metered)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onGo(photos && possible) }) { Text(stringResource(R.string.backup_go)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun Option(text: Int, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected, onClick = null, enabled = enabled)
        Text(stringResource(text))
    }
}

@Composable
private fun ChoiceDialog(choice: Choice, onDismiss: () -> Unit, onPick: (RemoteFile) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.backup_choose)) },
        text = {
            val backups = choice.backups
            when {
                backups == null -> CircularProgressIndicator(color = LocalClearColors.current.mark)
                backups.isEmpty() -> Body(R.string.backup_none)
                else -> LazyColumn {
                    items(backups) { (file, time) ->
                        TextButton({ onPick(file) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(timeText(time)) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

private fun timeText(time: LocalDateTime): String =
    time.format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT))

/** The running task, and how it ended until the user has read that. */
@Composable
private fun StateDialog(state: BackupState, onLeave: () -> Unit, onStop: () -> Unit, onDismiss: () -> Unit) {
    when (state) {
        BackupState.Idle -> Unit
        is BackupState.Running -> AlertDialog(
            // Only the button stops it. Back leads to the photos, while it goes on.
            onDismissRequest = onLeave,
            properties = DialogProperties(dismissOnClickOutside = false),
            title = { Text(stringResource(if (state.task.restores) R.string.restore_running else R.string.backup_running)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    val fraction = state.progress?.fraction
                    if (fraction == null) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator({ fraction }, Modifier.fillMaxWidth())
                    }
                    state.progress?.takeIf { state.task.photos }?.let { (done, total) ->
                        Text(if (total == null) "$done" else stringResource(R.string.progress, done, total))
                    }
                    if (state.task.photos) Body(R.string.backup_goes_on)
                }
            },
            confirmButton = { TextButton(onClick = onStop) { Text(stringResource(R.string.backup_stop)) } },
        )
        is BackupState.Done -> Ended(
            if (state.success.task.restores) R.string.restore_done else R.string.backup_done,
            onDismiss,
        ) { Result(state.success) }
        is BackupState.Failed -> Ended(
            if (state.task.restores) R.string.restore_failed else R.string.backup_failed,
            onDismiss,
        ) { Body(textOf(state.problem)) }
    }
}

@Composable
private fun Ended(title: Int, onDismiss: () -> Unit, content: @Composable () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) } },
    )
}

@Composable
private fun Result(success: Success) {
    val media = success.media
    if (success.task.photos) {
        val done = if (success.task.restores) R.plurals.restore_media_done else R.plurals.backup_media_done
        Body(pluralStringResource(done, media.done, media.done))
        if (media.present > 0) Body(pluralStringResource(R.plurals.backup_media_present, media.present, media.present))
        if (media.failed > 0) Body(pluralStringResource(R.plurals.backup_media_failed, media.failed, media.failed))
        if (success.withoutPlace) Body(R.string.backup_without_place)
        if (success.partial) Body(R.string.backup_partial)
    } else {
        Body(R.string.backup_data_only)
    }
}
