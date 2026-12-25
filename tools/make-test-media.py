#!/usr/bin/env python3
"""Writes test photos and videos for cleargallery to build/test-media.

Needs Python packages: Pillow. Needs programs: ffmpeg with libx264, libx265 and libvpx. The HEIC is
put together here, no package for it is needed. Copy the files to a test device and let MediaStore
read them:

    adb -s <serial> push build/test-media/. /sdcard/Pictures/cleargallery-test/
    adb -s <serial> push build/test-share/. /sdcard/Pictures/cleargallery-test-share/
    adb -s <serial> shell content call --uri content://media --method scan_volume --arg external_primary

build/test-share is for sharing: each file says where, when and with what it was made. With --share only
these are written. --tempo writes 100 photos of about 4 MB and a video of over 1 GB to build/test-tempo
instead, for measuring.

The dates are relative to the day the script runs. Each file's modification time is set as well,
which is where an item without a date taken stands. The script prints where each file belongs.
"""
import datetime as dt
import os
import shutil
import struct
import subprocess
import sys
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont, PngImagePlugin

BUILD = Path(__file__).resolve().parent.parent / "build"
OUT = BUILD / "test-media"
SHARE = BUILD / "test-share"
TEMPO = BUILD / "test-tempo"
# Brandenburg Gate
PLACE = (52.5163, 13.3777)
# To look for in what was shared
MAKER, MODEL = "cleargallery-maker", "cleargallery-model"

# EXIF tags
ORIENTATION, EXIF_IFD, GPS_IFD = 0x0112, 0x8769, 0x8825
MAKE_TAG, MODEL_TAG = 0x010F, 0x0110
DATE_ORIGINAL, OFFSET_ORIGINAL = 0x9003, 0x9011

TODAY = dt.date.today()
manifest = []


def local(day, hour=12, minute=0):
    """The moment as an aware time in the zone of this computer (the device should use the same)."""
    moment = dt.datetime.combine(day, dt.time(hour, minute))
    # Windows cannot convert dates far in the future, so they borrow this year's offset.
    zone = moment.replace(year=TODAY.year).astimezone().tzinfo
    return moment.replace(tzinfo=zone)


def stamp(path, moment):
    os.utime(path, (moment.timestamp(), moment.timestamp()))


def note(name, day, what):
    manifest.append((name, day, what))


def picture(label, size=(1200, 900), hue=0):
    """A colored picture with its label, a red top left corner and an arrow that points up."""
    image = Image.new("HSV", size, (hue % 256, 150, 200)).convert("RGB")
    draw = ImageDraw.Draw(image)
    w, h = size
    s = min(w, h)
    draw.rectangle((0, 0, s // 5, s // 5), fill=(210, 30, 30))
    draw.polygon([(w // 2, h // 10), (w // 2 - s // 6, h // 3), (w // 2 + s // 6, h // 3)], fill="white")
    draw.rectangle((w // 2 - s // 20, h // 3, w // 2 + s // 20, h // 2), fill="white")
    draw.text((w // 2, h * 2 // 3), label, fill="black", anchor="mm", font=ImageFont.load_default(s // 8))
    return image


def exif(taken=None, offset=True, place=False, orientation=None, camera=False):
    data = Image.Exif()
    if camera:
        data[MAKE_TAG], data[MODEL_TAG] = MAKER, MODEL
    if orientation:
        data[ORIENTATION] = orientation
    if taken:
        ifd = data.get_ifd(EXIF_IFD)
        ifd[DATE_ORIGINAL] = taken.strftime("%Y:%m:%d %H:%M:%S")
        if offset:
            # Without it MediaStore reports no date taken.
            text = taken.strftime("%z")
            ifd[OFFSET_ORIGINAL] = f"{text[:3]}:{text[3:]}"
    if place:
        def dms(value):
            degrees = int(value)
            minutes = int((value - degrees) * 60)
            return (degrees, minutes, round((value - degrees - minutes / 60) * 3600, 3))

        ifd = data.get_ifd(GPS_IFD)
        ifd[1], ifd[2] = "N", dms(PLACE[0])
        ifd[3], ifd[4] = "E", dms(PLACE[1])
    return data


def jpeg(name, moment, what="photo", size=(1200, 900), hue=0, dated=True, offset=True, place=False):
    path = OUT / name
    picture(path.stem, size, hue).save(path, quality=85, exif=exif(moment if dated else None, offset, place))
    stamp(path, moment)
    note(name, moment.date(), what)


# What an EXIF orientation does to the stored pixels before they are shown, undone.
UNDO = {
    1: None,
    2: Image.Transpose.FLIP_LEFT_RIGHT,
    3: Image.Transpose.ROTATE_180,
    4: Image.Transpose.FLIP_TOP_BOTTOM,
    5: Image.Transpose.TRANSPOSE,
    6: Image.Transpose.ROTATE_90,
    7: Image.Transpose.TRANSVERSE,
    8: Image.Transpose.ROTATE_270,
}


def orientations(day):
    for number, undo in UNDO.items():
        moment = local(day, 11, number)
        image = picture(f"turn {number}", (900, 1200), 20 * number)
        if undo is not None:
            image = image.transpose(undo)
        path = OUT / f"turn-{number}.jpg"
        image.save(path, quality=85, exif=exif(moment, orientation=number))
        stamp(path, moment)
        note(path.name, moment.date(), f"EXIF orientation {number}, shown upright")


def special(day):
    moment = local(day, 10)

    path = OUT / "transparent.png"
    image = Image.new("RGBA", (900, 900), (0, 0, 0, 0))
    ImageDraw.Draw(image).ellipse((150, 150, 750, 750), fill=(30, 140, 90, 255))
    image.save(path)
    stamp(path, moment)
    note(path.name, day, "PNG with transparency, date from the file")

    path = OUT / "moving.gif"
    frames = [picture(f"gif {i}", (400, 400), 60 * i) for i in range(3)]
    frames[0].save(path, save_all=True, append_images=frames[1:], duration=300, loop=0)
    stamp(path, moment)
    note(path.name, day, "animated GIF, date from the file")

    jpeg("panorama.jpg", local(day, 9), "panorama 12000 x 2000", size=(12000, 2000), hue=100)

    path = OUT / "truncated.jpg"
    picture("truncated", hue=180).save(path, quality=95, exif=exif(local(day, 8)))
    path.write_bytes(path.read_bytes()[:700])
    stamp(path, local(day, 8))
    note(path.name, day, "cut off JPEG")

    path = OUT / "empty.jpg"
    path.write_bytes(b"")
    stamp(path, local(day, 7))
    note(path.name, day, "0 byte JPEG")


def video(name, moment, seconds, color):
    path = OUT / name
    subprocess.run(
        ["ffmpeg", "-loglevel", "error", "-y",
         "-f", "lavfi", "-i", f"color=c={color}:s=640x480:d={seconds}:r=25",
         "-f", "lavfi", "-i", f"sine=frequency=440:duration={seconds}",
         "-shortest", "-c:v", "libx264", "-pix_fmt", "yuv420p", "-c:a", "aac",
         "-metadata", "creation_time=" + moment.astimezone(dt.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
         str(path)],
        check=True,
    )
    stamp(path, moment)
    note(name, moment.date(), f"video, {seconds} s")


def xmp():
    return f"""<?xpacket begin="" id="W5M0MpCehiHzreSzNTczkc9d"?><x:xmpmeta xmlns:x="adobe:ns:meta/">
<rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"><rdf:Description rdf:about=""
 xmlns:tiff="http://ns.adobe.com/tiff/1.0/" xmlns:exif="http://ns.adobe.com/exif/1.0/"
 tiff:Make="{MAKER}" tiff:Model="{MODEL}" exif:GPSLatitude="52,30.978N" exif:GPSLongitude="13,22.662E"/>
</rdf:RDF></x:xmpmeta><?xpacket end="w"?>""".encode()


def box(kind, *parts):
    data = b"".join(parts)
    return struct.pack(">I4s", 8 + len(data), kind) + data


def full_box(kind, version, flags, *parts):
    return box(kind, struct.pack(">I", version << 24 | flags), *parts)


def inner(data, *path):
    """The content of the box at [path], each found by its name: enough for what ffmpeg has just written."""
    for kind in path:
        at = data.index(kind)
        data = data[at + 4:at - 4 + int.from_bytes(data[at - 4:at], "big")]
    return data


def heic(path, image, exif_data):
    """One HEVC picture with an Exif and an XMP item, as phones write it but without tiles."""
    source, coded = path.with_suffix(".source.png"), path.with_suffix(".coded.mp4")
    image.save(source)
    subprocess.run(
        ["ffmpeg", "-loglevel", "error", "-y", "-i", str(source), "-frames:v", "1",
         "-vf", "scale=out_color_matrix=bt709:out_range=tv,format=yuv420p", "-c:v", "libx265", "-tag:v", "hvc1",
         "-x265-params", "log-level=error:info=0:keyint=1", "-crf", "18", str(coded)],
        check=True,
    )
    video = coded.read_bytes()
    source.unlink()
    coded.unlink()
    setup, picture_data = inner(video, b"hvcC"), inner(video, b"mdat")

    items = [
        (b"hvc1", b"", picture_data),
        (b"Exif", b"", struct.pack(">I", 6) + b"Exif\0\0" + exif_data.tobytes().removeprefix(b"Exif\0\0")),
        (b"mime", b"application/rdf+xml\0", xmp()),
    ]
    infos = [full_box(b"infe", 2, 0, struct.pack(">HH4s", number, 0, kind), b"\0", more)
             for number, (kind, more, _) in enumerate(items, 1)]
    properties = box(
        b"iprp",
        box(b"ipco",
            box(b"hvcC", setup),
            full_box(b"ispe", 0, 0, struct.pack(">II", *image.size)),
            box(b"colr", b"nclx", struct.pack(">HHHB", 1, 13, 1, 0)),
            full_box(b"pixi", 0, 0, bytes((3, 8, 8, 8)))),
        # Picture 1 has all four, and the decoder needs the first.
        full_box(b"ipma", 0, 0, struct.pack(">IHB", 1, 1, 4), bytes((0x81, 2, 3, 4))),
    )
    start = box(b"ftyp", b"heic", struct.pack(">I", 0), b"mif1heic")

    def meta(first):
        locations, at = b"", first
        for number, (_, _, data) in enumerate(items, 1):
            locations += struct.pack(">HHHII", number, 0, 1, at, len(data))
            at += len(data)
        return full_box(
            b"meta", 0, 0,
            full_box(b"hdlr", 0, 0, struct.pack(">I4s12x", 0, b"pict"), b"\0"),
            full_box(b"pitm", 0, 0, struct.pack(">H", 1)),
            full_box(b"iinf", 0, 0, struct.pack(">H", len(infos)), *infos),
            # Offsets and lengths of 4 bytes, no base.
            full_box(b"iloc", 0, 0, struct.pack(">BBH", 0x44, 0, len(items)), locations),
            # Exif and XMP describe the picture.
            full_box(b"iref", 0, 0, *(box(b"cdsc", struct.pack(">HHH", number, 1, 1)) for number in (2, 3))),
            properties,
        )

    first = len(start) + len(meta(0)) + 8
    path.write_bytes(start + meta(first) + box(b"mdat", *(data for _, _, data in items)))


def shared_video(path, moment, codecs, *more):
    subprocess.run(
        ["ffmpeg", "-loglevel", "error", "-y",
         "-f", "lavfi", "-i", "testsrc2=s=640x480:d=4:r=25", "-f", "lavfi", "-i", "sine=frequency=440:duration=4",
         "-shortest", *codecs, "-pix_fmt", "yuv420p",
         "-metadata", "creation_time=" + moment.astimezone(dt.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
         "-metadata", f"location={PLACE[0]:+08.4f}{PLACE[1]:+09.4f}/",
         "-metadata", f"make={MAKER}", "-metadata", f"model={MODEL}", *more, str(path)],
        check=True,
    )


def to_share():
    """Everything says it was taken today at the Brandenburg Gate with the camera of [MAKER]."""
    shutil.rmtree(SHARE, ignore_errors=True)
    SHARE.mkdir(parents=True)
    made = []

    def add(name, what):
        moment = local(TODAY, 0, 40 + len(made))
        made.append((name, moment, what))
        return SHARE / name, moment, exif(moment, place=True, camera=True)

    h264 = ("-c:v", "libx264", "-c:a", "aac")
    path, moment, _ = add("share-video.mp4", "MP4, place and camera in udta and in keys")
    shared_video(path, moment, h264, "-movflags", "use_metadata_tags")
    path, moment, _ = add("share-video.mov", "MOV, place and camera in udta")
    shared_video(path, moment, h264)
    path, moment, _ = add("share-video.webm", "WebM, cannot be cleaned")
    shared_video(path, moment, ("-c:v", "libvpx", "-b:v", "1M", "-c:a", "libopus"))

    path, _, data = add("share-motion.jpg", "JPEG with EXIF, XMP and a video behind it")
    picture("motion", hue=30).save(path, quality=90, exif=data, xmp=xmp())
    path.write_bytes(path.read_bytes() + (SHARE / "share-video.mp4").read_bytes())

    path, moment, _ = add("share-turned.jpg", "JPEG stored lying, EXIF orientation 6")
    picture("turned", (3000, 4000), 60).transpose(UNDO[6]).save(
        path, quality=90, exif=exif(moment, place=True, camera=True, orientation=6))

    path, _, data = add("share-text.png", "PNG with eXIf, tEXt and XMP")
    text = PngImagePlugin.PngInfo()
    text.add_text("Make", MAKER)
    text.add_text("Model", MODEL)
    text.add_itxt("XML:com.adobe.xmp", xmp().decode())
    picture("png", hue=90).save(path, pnginfo=text, exif=data)

    path, _, data = add("share-photo.webp", "WebP with EXIF and XMP")
    picture("webp", hue=120).save(path, quality=90, exif=data, xmp=xmp())

    path, _, data = add("share-photo.heic", "HEIC with EXIF and XMP")
    heic(path, picture("heic", hue=150), data)

    path, _, data = add("share-raw.dng", "TIFF named like a raw picture, cannot be cleaned")
    data[0xC612] = bytes((1, 4, 0, 0))  # DNGVersion
    picture("dng", hue=180).save(path, format="TIFF", exif=data)

    path, _, data = add("share-large.jpg", "JPEG with 6000 x 4000")
    picture("large", (6000, 4000), 210).save(path, quality=90, exif=data)

    path, _, data = add("share-clear.png", "PNG with 3000 x 3000 and transparency")
    image = Image.new("RGBA", (3000, 3000), (0, 0, 0, 0))
    ImageDraw.Draw(image).ellipse((500, 500, 2500, 2500), fill=(30, 140, 90, 255))
    image.save(path, exif=data)

    path, _, _ = add("share-moving.gif", "animated GIF with a comment")
    frames = [picture(f"gif {i}", (400, 400), 60 * i) for i in range(3)]
    frames[0].save(path, save_all=True, append_images=frames[1:], duration=300, loop=0, comment=f"{MAKER} {MODEL}")

    for name, moment, what in made:
        stamp(SHARE / name, moment)
        print(f"{name:22}{what}")
    print(f"{len(made)} files to share in {SHARE}")


def for_tempo():
    shutil.rmtree(TEMPO, ignore_errors=True)
    TEMPO.mkdir(parents=True)
    moment = local(TODAY, 0, 30)
    # Some noise, so that it takes the room of a real photo.
    size = (4000, 3000)
    image = Image.blend(picture("tempo", size), Image.effect_noise(size, 90).convert("RGB"), 0.13)
    first = TEMPO / "tempo-001.jpg"
    image.save(first, quality=90, exif=exif(moment, place=True, camera=True))
    stamp(first, moment)
    for number in range(2, 101):
        shutil.copy2(first, TEMPO / f"tempo-{number:03}.jpg")
    part, path = TEMPO / "part.mp4", TEMPO / "tempo-video.mp4"
    subprocess.run(
        ["ffmpeg", "-loglevel", "error", "-y", "-f", "lavfi", "-i", "testsrc2=s=1920x1080:r=25:d=4,noise=alls=60:allf=t",
         "-c:v", "libx264", "-preset", "ultrafast", "-qp", "14", "-pix_fmt", "yuv420p", str(part)],
        check=True,
    )
    rounds = 1_200_000_000 // part.stat().st_size + 1
    subprocess.run(["ffmpeg", "-loglevel", "error", "-y", "-stream_loop", str(rounds - 1), "-i", str(part), "-c", "copy",
                    "-metadata", f"location={PLACE[0]:+08.4f}{PLACE[1]:+09.4f}/", str(path)], check=True)
    part.unlink()
    stamp(path, moment)
    print(f"100 photos of {first.stat().st_size / 1e6:.1f} MB and a video of {path.stat().st_size / 1e6:.0f} MB in {TEMPO}")


def main():
    if "--tempo" in sys.argv:
        return for_tempo()
    to_share()
    if "--share" in sys.argv:
        return
    shutil.rmtree(OUT, ignore_errors=True)
    OUT.mkdir(parents=True)

    def ago(days):
        return TODAY - dt.timedelta(days=days)

    # 8 turned, 5 special and 47 others are 60 pictures.
    orientations(ago(2))
    special(ago(3))

    for i in range(1, 7):
        jpeg(f"today-{i}.jpg", local(TODAY, 0, i), hue=10 * i, place=i <= 2)
    for i in range(1, 6):
        jpeg(f"yesterday-{i}.jpg", local(ago(1), 15, i), hue=60 + 10 * i, place=i == 1)
    # Older months of this and earlier years, a few per day, so the scroller has a way to go.
    for group, days in enumerate((20, 50, 85, 120, 180, 240, 330, 400, 700)):
        for i in range(1, 4 if group < 8 else 3):
            jpeg(f"older-{group + 1}-{i}.jpg", local(ago(days), 14, i), hue=23 * group + 5 * i, place=i == 2)
    jpeg("date-1970.jpg", local(dt.date(1970, 6, 15)), "taken in 1970", hue=40)
    jpeg("date-2099.jpg", local(dt.date(2099, 6, 15)), "taken in 2099", hue=140)
    for i in range(1, 7):
        jpeg(f"no-date-{i}.jpg", local(dt.date(2025, 3, 5), 12, i), "no EXIF date, date from the file",
             hue=200 + 5 * i, dated=False)
    # A date without its time zone: MediaStore ignores it, so these stand at the file date.
    for i in range(1, 3):
        path = OUT / f"no-offset-{i}.jpg"
        picture(path.stem, hue=220).save(path, quality=85, exif=exif(local(dt.date(2024, 8, 10), 12, i), offset=False))
        stamp(path, local(dt.date(2025, 1, 20), 12, i))
        note(path.name, dt.date(2025, 1, 20), "EXIF says 2024-08-10 without offset, date from the file")

    video("video-today.mp4", local(TODAY, 0, 30), 5, "darkblue")
    video("video-older.mp4", local(ago(20), 16), 75, "darkgreen")
    path = OUT / "video-broken.mp4"
    path.write_bytes(b"\x00\x00\x00\x18ftypmp42" + os.urandom(4000))
    stamp(path, local(ago(3), 6))
    note(path.name, ago(3), "broken MP4")

    for name, day, what in sorted(manifest, key=lambda entry: (entry[1], entry[0]), reverse=True):
        print(f"{day}  {name:22}{what}")
    pictures = sum(1 for name, *_ in manifest if not name.endswith(".mp4"))
    print(f"{pictures} pictures and {len(manifest) - pictures} videos in {OUT}")


if __name__ == "__main__":
    main()
