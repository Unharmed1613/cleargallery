package eu.cleargallery.app.backup

import android.app.backup.BackupAgent
import android.app.backup.BackupDataInput
import android.app.backup.BackupDataOutput
import android.app.backup.BackupManager
import android.app.backup.FullBackupDataOutput
import android.content.Context
import android.os.ParcelFileDescriptor
import androidx.core.content.edit

/** Whether Android may put the app's data into the Google account. Off until the user turns it on. */
class GoogleBackup(private val context: Context) {
    private val store = context.getSharedPreferences("google_backup", Context.MODE_PRIVATE)

    var on: Boolean
        get() = store.getBoolean("on", false)
        set(value) {
            // Written before the agent may run, which does so without the rest of the app.
            store.edit(commit = true) { putBoolean("on", value) }
            BackupManager(context).dataChanged()
        }
}

/** Runs in Android's backup. It holds the app's data back from the cloud unless the user wants it there. */
class GoogleBackupAgent : BackupAgent() {
    override fun onFullBackup(data: FullBackupDataOutput) {
        val toOtherPhone = data.transportFlags and FLAG_DEVICE_TO_DEVICE_TRANSFER != 0
        if (toOtherPhone || GoogleBackup(this).on) super.onFullBackup(data)
    }

    // Only for the older kind of backup, which this app does not use.
    override fun onBackup(old: ParcelFileDescriptor?, data: BackupDataOutput?, new: ParcelFileDescriptor?) = Unit
    override fun onRestore(data: BackupDataInput?, version: Int, new: ParcelFileDescriptor?) = Unit
}
