#!/usr/bin/env python3
"""Writes many small, different JPEGs for the speed measurements of cleargallery.

Needs Pillow. The pictures go straight into a tar archive under build/load-test, so the computer
never holds 50,000 single files. Copy it to a throwaway emulator, unpack it and let MediaStore read it:

    adb -s <serial> push build/load-test/load.tar /sdcard/load.tar
    adb -s <serial> shell mkdir -p /sdcard/Pictures/cleargallery-load
    adb -s <serial> shell tar -xf /sdcard/load.tar -C /sdcard/Pictures/cleargallery-load
    adb -s <serial> shell rm /sdcard/load.tar
    adb -s <serial> shell content call --uri content://media --method scan_volume --arg external_primary

Count what MediaStore knows:

    adb -s <serial> shell "content query --uri content://media/external/images/media --projection _id | wc -l"

Each picture has its own number, a date taken with time zone and the same modification time.
The dates are spread evenly over ten years before the day the script runs.

--steady N writes N more pictures as single files to build/load-test/steady, to be copied to the
device one after the other while the timeline is open.
"""
import argparse
import datetime as dt
import io
import random
import shutil
import tarfile
import time
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

OUT = Path(__file__).resolve().parent.parent / "build" / "load-test"

# EXIF tags
EXIF_IFD, DATE_ORIGINAL, OFFSET_ORIGINAL = 0x8769, 0x9003, 0x9011

SIZE = (320, 240)


def jpeg(number, moment, font):
    """A small picture that no other number gives: color, blocks and the number itself."""
    chance = random.Random(number)
    image = Image.new("RGB", SIZE, tuple(chance.randrange(40, 216) for _ in range(3)))
    draw = ImageDraw.Draw(image)
    w, h = SIZE
    for _ in range(4):
        x, y = chance.randrange(w), chance.randrange(h)
        color = tuple(chance.randrange(256) for _ in range(3))
        draw.rectangle((x, y, x + chance.randrange(20, 120), y + chance.randrange(20, 90)), fill=color)
    draw.text((w // 2, h // 2), str(number), fill="white", anchor="mm", font=font,
              stroke_width=2, stroke_fill="black")

    exif = Image.Exif()
    ifd = exif.get_ifd(EXIF_IFD)
    ifd[DATE_ORIGINAL] = moment.strftime("%Y:%m:%d %H:%M:%S")
    zone = moment.strftime("%z")
    ifd[OFFSET_ORIGINAL] = f"{zone[:3]}:{zone[3:]}"

    data = io.BytesIO()
    image.save(data, "JPEG", quality=75, exif=exif)
    return data.getvalue()


def moments(count, years, end):
    """`count` moments, newest first, spread evenly over `years` before `end`."""
    step = dt.timedelta(days=365.25 * years) / count
    return (end - step * i for i in range(count))


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--count", type=int, default=50_000, help="pictures in the archive")
    parser.add_argument("--years", type=int, default=10, help="time span of the dates")
    parser.add_argument("--steady", type=int, default=0, help="additional single files")
    args = parser.parse_args()

    started = time.monotonic()
    shutil.rmtree(OUT, ignore_errors=True)
    OUT.mkdir(parents=True)
    font = ImageFont.load_default(48)
    now = dt.datetime.now(dt.timezone.utc).astimezone().replace(microsecond=0)

    archive = OUT / "load.tar"
    with tarfile.open(archive, "w") as tar:
        for number, moment in enumerate(moments(args.count, args.years, now), start=1):
            data = jpeg(number, moment, font)
            entry = tarfile.TarInfo(f"load-{number:05}.jpg")
            entry.size = len(data)
            entry.mtime = int(moment.timestamp())
            tar.addfile(entry, io.BytesIO(data))
            if number % 5000 == 0:
                print(f"{number} of {args.count}", flush=True)

    if args.steady:
        folder = OUT / "steady"
        folder.mkdir()
        for i in range(1, args.steady + 1):
            (folder / f"steady-{i:03}.jpg").write_bytes(jpeg(args.count + i, now, font))

    print(f"{args.count} pictures in {archive} ({archive.stat().st_size / 1e6:.1f} MB)"
          f", {args.steady} single files, {time.monotonic() - started:.1f} s")


if __name__ == "__main__":
    main()
