package eu.cleargallery.app.backup

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.cleargallery.app.ui.Access
import eu.cleargallery.app.ui.mediaAccess
import eu.cleargallery.app.ui.theme.ClearGalleryTheme
import java.time.LocalDateTime

/** Backups: as a file, at a cloud service and in Android's own backup. */
class BackupActivity : ComponentActivity() {
    private val model: BackupViewModel by viewModels()
    private var access by mutableStateOf(Access.NONE)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        access = mediaAccess(this)
        // Turned or restored, it still has the address it was opened with, which is used up.
        if (savedInstanceState == null) answer(intent)
        setContent { ClearGalleryTheme { Content() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        answer(intent)
    }

    private fun answer(intent: Intent) {
        if (intent.action == Intent.ACTION_VIEW) intent.data?.let(model::browserAnswered)
    }

    override fun onStart() {
        super.onStart()
        model.watch(true)
    }

    override fun onStop() {
        model.watch(false)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        access = mediaAccess(this)
        if (access != Access.NONE) model.readLibrary()
    }

    @androidx.compose.runtime.Composable
    private fun Content() {
        // What was chosen before Android's file picker opened.
        var photos by rememberSaveable { mutableStateOf(false) }
        val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { file ->
            if (file != null) model.start(Task.ToFile(file, photos))
        }
        val load = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { file ->
            if (file != null) model.start(Task.FromFile(file, photos))
        }
        val google = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            if (result.resultCode == RESULT_OK) model.googleAnswered(result.data)
        }
        // Without it the backup runs all the same, only unseen.
        val notify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
        fun askToNotify() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) notify.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        val notice by model.notice.collectAsStateWithLifecycle()
        notice?.let {
            val text = if (it.name == null) stringResource(it.text) else stringResource(it.text, it.name)
            LaunchedEffect(it) {
                Toast.makeText(this@BackupActivity, text, Toast.LENGTH_LONG).show()
                model.noticed()
            }
        }

        BackupScreen(
            model,
            access,
            onBack = ::finish,
            onSave = {
                photos = it
                open { save.launch(backupName(LocalDateTime.now()) + ".zip") }
            },
            onLoad = {
                photos = it
                // Some file managers know no type for either kind of backup.
                open { load.launch(arrayOf("*/*")) }
            },
            onCloud = { task ->
                model.start(task)
                if (task.photos) askToNotify()
            },
            onConnect = { service ->
                model.connect(
                    service,
                    browse = { page ->
                        try {
                            startActivity(Intent(Intent.ACTION_VIEW, page))
                        } catch (_: ActivityNotFoundException) {
                            model.connectFailed(service)
                        }
                    },
                    ask = { google.launch(IntentSenderRequest.Builder(it).build()) },
                )
            },
        )
    }

    private fun open(picker: () -> Unit) = try {
        picker()
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, eu.cleargallery.app.R.string.problem_file, Toast.LENGTH_LONG).show()
    }
}
