# Albums are real folders

An album is a directory in shared storage, and adding an item to an album moves the file. Albums therefore survive an uninstall and are visible to other apps.

## Considered Options

- **Albums as references in the app's database**: an item could be in several albums and nothing would need to be moved, but the albums would be lost on uninstall and invisible to other apps.

## Consequences

An item is in exactly one album. Albums need moving files, so both ship together after version 1.0. Favorites are the opposite case on purpose: they live only in the app's database, so that marking one never triggers a system confirmation.
