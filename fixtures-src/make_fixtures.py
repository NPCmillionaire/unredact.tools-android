"""Generate deliberately leaky images for the Android unit tests.

Usage: fixtures-src/.venv/bin/python -I fixtures-src/make_fixtures.py app/src/test/resources/fixtures
Mirrors unredact.tools/tests/make_fixtures.py (leaky_jpeg) plus phone-specific cases.
"""
import io
import os
import struct
import sys
import zipfile
import zlib

import piexif
import pillow_heif
from PIL import Image, ImageDraw, PngImagePlugin

out = sys.argv[1]
os.makedirs(out, exist_ok=True)
P = lambda n: os.path.join(out, n)  # noqa: E731

XMP = (b'<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">'
       b'<rdf:Description xmlns:xmp="http://ns.adobe.com/xap/1.0/" xmlns:photoshop="http://ns.adobe.com/photoshop/1.0/" '
       b'xmlns:xmpMM="http://ns.adobe.com/xap/1.0/mm/" xmlns:dc="http://purl.org/dc/elements/1.1/" '
       b'xmp:CreatorTool="Adobe Photoshop 25.0" photoshop:City="Youngstown" '
       b'xmpMM:OriginalDocumentID="xmp.did:ABC-123"><dc:creator><rdf:Seq><rdf:li>Jane Q Public</rdf:li>'
       b'</rdf:Seq></dc:creator></rdf:Description></rdf:RDF></x:xmpmeta>')


def seg(marker, payload):
    return bytes([0xFF, marker]) + (len(payload) + 2).to_bytes(2, "big") + payload


def iptc_app13():
    def ds(rec, num, val):
        v = val.encode()
        return bytes([0x1C, rec, num]) + len(v).to_bytes(2, "big") + v
    iim = ds(2, 80, "Jane Q Public") + ds(2, 90, "Youngstown") + ds(2, 101, "USA")
    res = b"8BIM" + (0x0404).to_bytes(2, "big") + b"\x00\x00" + len(iim).to_bytes(4, "big") + iim
    if len(iim) % 2:
        res += b"\x00"
    return seg(0xED, b"Photoshop 3.0\x00" + res)


def gps_ifd():
    return {piexif.GPSIFD.GPSLatitudeRef: b"N",
            piexif.GPSIFD.GPSLatitude: ((41, 1), (5, 1), (5123, 100)),
            piexif.GPSIFD.GPSLongitudeRef: b"W",
            piexif.GPSIFD.GPSLongitude: ((80, 1), (39, 1), (1234, 100)),
            piexif.GPSIFD.GPSAltitude: (312, 1),
            piexif.GPSIFD.GPSImgDirection: (271, 1)}


def leaky_jpeg():
    full = Image.new("RGB", (800, 600), (90, 140, 200))
    d = ImageDraw.Draw(full)
    d.rectangle([600, 400, 780, 580], fill=(255, 0, 0))
    thumb = full.copy()
    thumb.thumbnail((160, 120))
    tb = io.BytesIO()
    thumb.save(tb, "JPEG")
    img = full.crop((0, 0, 500, 500))
    exif = {
        "0th": {piexif.ImageIFD.Make: b"Apple", piexif.ImageIFD.Model: b"iPhone 15 Pro",
                piexif.ImageIFD.Software: b"Adobe Photoshop 25.0 (Macintosh)",
                piexif.ImageIFD.Artist: b"Jane Q Public",
                piexif.ImageIFD.DateTime: b"2026:11:10 21:14:03"},
        "Exif": {piexif.ExifIFD.DateTimeOriginal: b"2026:11:10 21:14:03",
                 piexif.ExifIFD.OffsetTimeOriginal: b"-05:00",
                 piexif.ExifIFD.BodySerialNumber: b"F2LXK9ABC123",
                 piexif.ExifIFD.CameraOwnerName: b"jane",
                 piexif.ExifIFD.LensSerialNumber: b"LS-998877",
                 piexif.ExifIFD.MakerNote: b"Apple iOS\x00" + bytes(range(64))},
        "GPS": gps_ifd(),
        "1st": {}, "thumbnail": tb.getvalue(),
    }
    buf = io.BytesIO()
    img.save(buf, "JPEG", exif=piexif.dump(exif), quality=90,
             comment=b"saved from C:\\Users\\jsmith\\Desktop\\pics")
    data = buf.getvalue()
    data = data[:2] + seg(0xE1, b"http://ns.adobe.com/xap/1.0/\x00" + XMP) + iptc_app13() + data[2:]
    # Motion photo: an MP4 appended after EOI (what Pixel / Samsung do).
    mp4 = struct.pack(">I", 24) + b"ftypmp42" + b"\x00" * 12 + b"\x00\x00\x00\x08mdat" + os.urandom(200)
    open(P("leaky.jpg"), "wb").write(data + mp4)


def clean_jpeg():
    Image.new("RGB", (64, 48), (10, 200, 30)).save(P("clean.jpg"), "JPEG", quality=90)


def rotated_jpeg():
    # Stored landscape 40x20 (left half red); orientation 6 = display rotated 90deg CW -> 20x40.
    img = Image.new("RGB", (40, 20), (0, 0, 255))
    ImageDraw.Draw(img).rectangle([0, 0, 19, 19], fill=(255, 0, 0))
    exif = piexif.dump({"0th": {piexif.ImageIFD.Orientation: 6, piexif.ImageIFD.Make: b"Google",
                                piexif.ImageIFD.Model: b"Pixel 10"}, "Exif": {}, "GPS": gps_ifd()})
    img.save(P("rotated.jpg"), "JPEG", exif=exif, quality=95)


def appended_jpeg():
    buf = io.BytesIO()
    Image.new("RGB", (32, 32), (120, 120, 120)).save(buf, "JPEG")
    z = io.BytesIO()
    with zipfile.ZipFile(z, "w") as zf:
        zf.writestr("secret.txt", "the real plan " * 20)
    open(P("appended.jpg"), "wb").write(buf.getvalue() + z.getvalue())


def ai_png():
    img = Image.new("RGBA", (50, 30), (200, 10, 10, 255))
    info = PngImagePlugin.PngInfo()
    info.add_text("parameters", "a photo of my house at 42 Elm St, Steps: 30, Seed: 1234, Model: sdxl")
    info.add_itxt("Comment", "exported from /Users/alice/Pictures/house.psd", zip=True)
    info.add_text("Author", "Alice Example", zip=True)
    exif = piexif.dump({"0th": {piexif.ImageIFD.Make: b"samsung", piexif.ImageIFD.Model: b"SM-S938U"},
                        "Exif": {}, "GPS": {}})
    img.save(P("ai.png"), "PNG", pnginfo=info, exif=exif)
    # Add a tIME chunk + trailing bytes after IEND by hand.
    raw = open(P("ai.png"), "rb").read()
    t = struct.pack(">HBBBBB", 2026, 11, 10, 21, 14, 3)
    chunk = struct.pack(">I", 7) + b"tIME" + t + struct.pack(">I", zlib.crc32(b"tIME" + t) & 0xFFFFFFFF)
    i = raw.find(b"IDAT") - 4
    open(P("ai.png"), "wb").write(raw[:i] + chunk + raw[i:])


def exif_webp():
    img = Image.new("RGB", (60, 40), (5, 5, 250))
    exif = piexif.dump({"0th": {piexif.ImageIFD.Make: b"Google", piexif.ImageIFD.Model: b"Pixel 10 Pro"},
                        "Exif": {piexif.ExifIFD.DateTimeOriginal: b"2026:07:04 12:00:00"},
                        "GPS": gps_ifd()})
    img.save(P("exif.webp"), "WEBP", exif=exif, xmp=XMP, quality=90)


def phone_heic():
    img = Image.new("RGB", (64, 64), (250, 250, 5))
    exif = piexif.dump({"0th": {piexif.ImageIFD.Make: b"Apple", piexif.ImageIFD.Model: b"iPhone 17"},
                        "Exif": {piexif.ExifIFD.DateTimeOriginal: b"2026:08:01 09:30:00"},
                        "GPS": gps_ifd()})
    pillow_heif.from_pillow(img).save(P("phone.heic"), exif=exif, xmp=XMP, quality=80)


def garbage():
    # Truncated / corrupt files must never crash the scanner.
    raw = open(P("leaky.jpg"), "rb").read()
    open(P("truncated.jpg"), "wb").write(raw[:900])
    open(P("notanimage.bin"), "wb").write(b"hello world" * 10)


for fn in (leaky_jpeg, clean_jpeg, rotated_jpeg, appended_jpeg, ai_png, exif_webp, phone_heic, garbage):
    fn()
print("wrote", sorted(os.listdir(out)))

