# cleargallery

A plain photo and video gallery for Android. No account, no ads, no tracking, and no cloud unless you connect your own for backups.

**Status:** version 1.1 is built, not yet released.

What it does:

- Timeline of all photos and videos, with fast jumps to any month or year
- Folders on the device, and video playback inside the app
- Albums that are real folders: move or copy photos and videos into them, and rename files
- Folders you do not want in the timeline can be hidden
- Tile size by pinching
- Opening photos and videos from other apps, such as a file manager
- Favorites, and selecting many items with one swipe
- Sharing, photo details, and deleting to Android's own trash with undo
- Backups as a file, or to your own Koofr, Google Drive or Dropbox, with or without the photos. The internet is used for nothing else
- English and German

It is built for large collections: with 50,000 pictures on an emulator, the timeline is on screen about 0.3 seconds after a cold start. How this was measured is in [docs/tempo.md](docs/tempo.md) (in German).

Kotlin and Jetpack Compose, Android 11 and newer. Terms are defined in [GLOSSARY.md](GLOSSARY.md), the reasons behind key decisions in [docs/adr](docs/adr).

## License

The source code is public so that anyone can read and review it. It is **not open source**: using, running, building, copying, modifying or distributing it requires written permission from the rights holder, Timo Genzen. See [LICENSE](LICENSE).
