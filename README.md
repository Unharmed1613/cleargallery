# cleargallery

A plain photo and video gallery for Android. No cloud, no account, no ads, no tracking.

**Status:** version 1.2 is built, not yet released.

What it does:

- Timeline of all photos and videos, with fast jumps to any month or year
- Folders on the device, and video playback inside the app
- Albums that are real folders: move or copy photos and videos into them, and rename files
- Folders you do not want in the timeline can be hidden
- Tile size by pinching
- Opening photos and videos from other apps, such as a file manager
- Favorites, and selecting many items with one swipe
- Sharing without place and camera data, and with smaller photos if you like
- Photo details, and deleting to Android's own trash with undo
- No internet permission
- English and German

It is built for large collections: with 50,000 pictures on an emulator, the timeline is on screen about 0.3 seconds after a cold start. How this was measured is in [docs/tempo.md](docs/tempo.md) (in German).

Sharing without place and camera data sends a cleaned copy; the original stays as it is. Its limits:

- What a camera's encoder wrote into the coded picture and sound of a video stays, and so do the color profile and the auxiliary images of a HEIC file. They can hint at the device, and some cameras put the time or the place into the video itself.
- Subtitles, chapters, the extra data for HDR photos and the video of a motion photo are left out of the copy.
- The file name stays.
- For files that cannot be cleaned, such as WebM videos and raw photos, the app asks before anything goes out.

Kotlin and Jetpack Compose, Android 11 and newer. Terms are defined in [GLOSSARY.md](GLOSSARY.md), the reasons behind key decisions in [docs/adr](docs/adr).

## License

The source code is public so that anyone can read and review it. It is **not open source**: using, running, building, copying, modifying or distributing it requires written permission from the rights holder, Timo Genzen. See [LICENSE](LICENSE).
