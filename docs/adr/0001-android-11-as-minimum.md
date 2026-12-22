# Android 11 as the minimum version

cleargallery supports Android 11 (API 30) and newer, although clearsum, whose tech stack it follows, starts at Android 8. The system trash and one confirmation for many items exist only from Android 11 on, and an app that deletes and moves people's photos should have a single, well-tested path for it.

## Considered Options

- **Android 8 and newer**: rejected, because Android 8 to 10 have no system trash. Deleting would be final there, and every delete and move would need a second code path.

## Consequences

From Android 12 on, users can grant the special "media management" access (`MANAGE_MEDIA`), which removes the confirmation for each change. The app offers it once. Without it, and on Android 11, Android asks once per action.
