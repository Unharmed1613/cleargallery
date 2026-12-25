# Access to the cloud services

Each service must know the app before anyone can sign in. The values go into `cloud.properties`. A service without its values is not offered. The app has values of its own and does not use those of clearnotes: the user would otherwise be asked to let in "clearnotes", and Google ties the access to the package name.

For a try, values can also be given to Gradle: `-Pcloud.dropboxKey=…`, `-Pcloud.koofrId=…`, `-Pcloud.koofrSecret=…`, `-Pcloud.googleDrive=true`.

## Dropbox

1. <https://www.dropbox.com/developers/apps>, "Create app": scoped access, type **App folder**, name `cleargallery`.
2. Permissions: `account_info.read`, `files.metadata.read`, `files.content.read`, `files.content.write`.
3. Redirect URIs: `eu.cleargallery.app://oauth/dropbox` and `eu.cleargallery.app.debug://oauth/dropbox`.
4. The "App key" is `dropboxKey`. The secret is not needed (PKCE).
5. Before the release, "Apply for production", otherwise the number of users is limited.

## Koofr

1. <https://app.koofr.net>, Preferences, Developer, OAuth applications: new application `cleargallery`.
2. Scopes: `user.read mounts.read files.read files.edit`.
3. Redirect URIs: `eu.cleargallery.app://oauth/koofr` and `eu.cleargallery.app.debug://oauth/koofr`.
4. ID and secret are `koofrId` and `koofrSecret`. Koofr has no PKCE, so the secret is part of the app, as with clearnotes.
5. Koofr has to approve the application for public use.

## Google Drive

1. <https://console.cloud.google.com>: a project `cleargallery` with the Google Drive API turned on.
2. Consent screen: external, scope `https://www.googleapis.com/auth/drive.file` only (not sensitive), status "In production".
3. An OAuth client of the type Android for each package and signing key:
   - `eu.cleargallery.app` with the SHA-1 of the app signing key
   - `eu.cleargallery.app.debug` with the SHA-1 of `keystore/debug.keystore`
4. Then `googleDrive=true`. There is no value to copy: Google knows the app by its package name and key.

## Not verified yet

Written after the documentation and the code of clearnotes, and tested against small copies of the services (`CloudTest`). To check with real accounts:

- Koofr: whether `modified` sets the date of an uploaded file. If not, backups still work, and restored photos without a date taken stand at the day of the upload.
- Koofr: how it reports a full storage.
- All: a video of more than 150 MB, a lost connection in the middle, access withdrawn at the service.
