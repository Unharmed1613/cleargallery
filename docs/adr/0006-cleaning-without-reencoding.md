# Files are cleaned without encoding them again

For sharing without place and camera data, cleargallery takes the container of a file apart itself and keeps only what is on a list of known, needed parts. The coded picture and sound are copied as they are. A format or a part of the structure that the app does not know makes the file count as not cleanable, and the app asks before it goes out.

## Considered Options

- **Encoding again**: would drop almost everything at once, rejected because every share would lose quality, and videos would take minutes.
- **`ExifInterface` alone**: removes the EXIF tags it knows, rejected because remains of XMP, data behind the end of the picture and all videos keep their metadata.
- **A new library**: rejected, because the app would have to trust it with exactly the promise it makes, and it would be one more dependency to keep up to date.

## Consequences

An unknown part is dropped or the file is refused, so a new kind of metadata does not slip through unseen. In return, new formats need work on the cleaners.

MP4, MOV, HEIC and AVIF name positions in the file. They are therefore emptied in place: metadata boxes become free space, and all bytes in `mdat` that belong to no picture or sound that stays are overwritten with zeros. The copy is mostly as large as the original. Brands of camera makers in `ftyp` are replaced with neutral ones.

Some things stay in the copy and can hint at the device:

- What the encoder wrote into the coded picture and sound. Some cameras put the time or the place there.
- The color profile, which can name a maker.
- The thumbnail and the auxiliary images of HEIC, whose type can tell that an Apple device was used. Emptying them would show rubbish in some viewers.
- The file name.

Some things are lost: subtitles, chapters, the extra data for HDR photos (gain maps), further pictures in a JPEG file, and the video of a motion photo.
