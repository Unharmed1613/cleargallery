# The locked folder's key is not bound to the screen lock

The locked folder opens with the phone's screen lock, but its key in the Android Keystore is not created as authentication-bound; the app checks the lock itself. Android permanently invalidates authentication-bound keys when the screen lock is turned off, and that would destroy the user's photos.

## Considered Options

- **Authentication-bound key**: stronger on a compromised device, rejected because turning off the screen lock would lose every photo without a backup.
- **A PIN of its own**: would keep out people who know the phone's PIN, rejected in favor of having nothing new to remember.

## Consequences

Without a screen lock the folder stays closed until one is set up again. The key still never leaves the device, so uninstalling the app or losing the phone loses the photos. The way out is a backup file encrypted with a password, and the folder always shows how many items are not backed up.
