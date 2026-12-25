# cleargallery

A gallery for Android that shows, organizes and shares the photos and videos on a device. German terms used in the app are given in brackets.

## Viewing

**Item** (Element):
A single photo or video on the device.
_Avoid_: Media, asset, file

**Library** (Mediathek):
All **Items** on the device as Android keeps track of them. cleargallery reads it and does not own it.
_Avoid_: Gallery, collection, media store

**Timeline** (Zeitachse):
All **Items** ordered by the date they were taken, regardless of their **Folder**.
_Avoid_: Feed, stream, camera roll

**Folder** (Ordner):
A directory on the device that holds at least one **Item**. Every **Item** is in exactly one.
_Avoid_: Bucket, directory

**Album** (Album):
A **Folder** the user created in cleargallery. An **Item** is therefore never in two **Albums**.
_Avoid_: Collection, group, tag

**Hidden folder** (Ausgeblendeter Ordner):
A **Folder** whose **Items** are left out of the **Timeline** but can still be opened. It is not protected.
_Avoid_: Locked folder, excluded folder

**Favorite** (Favorit):
An **Item** the user has marked with a heart in cleargallery. Other apps do not see the mark.
_Avoid_: Star, like

**Details** (Bilddetails):
Date, camera, size and place of an **Item**.
_Avoid_: Metadata, info

## Deleting

**Trash** (Gelöscht):
Android's own holding place for deleted **Items**. Android, not cleargallery, decides when they are removed for good.
_Avoid_: Recycle bin, archive

**Restore** (Wiederherstellen):
To bring an **Item** back from the **Trash**.
_Avoid_: Undo, recover

## Protecting

**Locked folder** (Gesperrter Ordner):
The one encrypted place in cleargallery that opens only with the phone's screen lock. It is not a **Folder**, and its **Items** appear nowhere else.
_Avoid_: Vault, safe, hidden folder

**Backup** (Sicherung):
A copy of the **App data**, and on request of the photos and videos, in a file or at a **Cloud service**. Not encrypted. The one of the **Locked folder** will be a file of its own with a password.
_Avoid_: Export, sync

**App data** (App-Daten):
What cleargallery itself stores: the **Favorites**, the hidden **Folders** and the size of the tiles.
_Avoid_: Settings

**Cloud service** (Cloud-Dienst):
Koofr, Google Drive or Dropbox, in an account of the user.
_Avoid_: Server, provider

**Google backup** (Google-Backup):
Android's own backup of the **App data** in the user's Google account. It never holds photos and has nothing to do with Google Drive as a **Cloud service**.

**Redact** (Schwärzen):
To cover part of a photo with an opaque bar that cannot be removed from the saved picture.
_Avoid_: Blur, pixelate, censor

## Cleaning up

**Duplicates** (Gleiche Bilder):
**Items** with identical content.

**Similar photos** (Ähnliche Bilder):
Photos that look almost the same but are not **Duplicates**, such as several shots of one scene.
_Avoid_: Duplicates
