# Internet permission, only for backups to the user's own cloud

cleargallery backs up directly to Koofr, Google Drive and Dropbox, as clearnotes does. That needs the internet permission, earlier than ADR 0004 expected. The app talks to no other server, and only after the user has connected a service and started a backup or a restore. Without that it stays offline.

## Considered Options

- **Hand the backup file to the provider's own app** through Android's file picker, as clearpass does: no permission, but photos would go up as one file of many gigabytes each time.
- **A server of our own**: we would hold the photos of others.

## Consequences

- Store texts and the privacy policy may no longer promise "no internet access". Google Play wants a declaration for the foreground service (data sync).
- Google Drive needs Google Play services, a closed library. On phones without them the service is not offered.
- Photos go up one by one as plain files. So a backup that broke off goes on where it was, and the user can see the photos at the service. They are not encrypted.
- Nothing is ever deleted at the service.
- The Google backup of Android holds only the data of the app, never photos, and is off until the user turns it on.
