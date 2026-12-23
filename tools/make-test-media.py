#!/usr/bin/env python3
"""Writes test photos and videos for cleargallery to build/test-media.

Needs Pillow and ffmpeg. Copy the files to a test device and let MediaStore read them:

    adb -s <serial> push build/test-media/. /sdcard/Pictures/cleargallery-test/
    adb -s <serial> shell content call --uri content://media --method scan_volume --arg external_primary

The dates are relative to the day the script runs. Each file's modification time is set as well,
which is where an item without a date taken stands. The script prints where each file belongs.
"""
import datetime as dt
import os
import shutil
import subprocess
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

OUT = Path(__file__).resolve().parent.parent / "build" / "test-media"
# Brandenburg Gate
PLACE = (52.5163, 13.3777)

# EXIF tags
ORIENTATION, EXIF_IFD, GPS_IFD = 0x0112, 0x8769, 0x8825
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


def exif(taken=None, offset=True, place=False, orientation=None):
    data = Image.Exif()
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


def main():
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
