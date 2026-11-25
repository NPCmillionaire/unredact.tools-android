"""A realistic phone photo for the store screenshots (ScreenshotTest).

The pixels are a public-domain NASA crew portrait; the metadata is what a Pixel camera writes,
with an invented owner and a public location (Space Center Houston).
Usage: fixtures-src/.venv/bin/python -I fixtures-src/make_showcase.py
"""
import io
import os
import struct

import piexif
from PIL import Image

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
FIX = os.path.join(ROOT, "app/src/test/resources/fixtures")
OUT = os.path.join(FIX, "showcase")
os.makedirs(OUT, exist_ok=True)


def seg(marker, payload):
    return bytes([0xFF, marker]) + (len(payload) + 2).to_bytes(2, "big") + payload


img = Image.open(os.path.join(FIX, "crew_nasa_pd.jpg")).convert("RGB")
thumb = img.copy()
thumb.thumbnail((256, 256))
tb = io.BytesIO()
thumb.save(tb, "JPEG", quality=80)

exif = {
    "0th": {piexif.ImageIFD.Make: b"Google", piexif.ImageIFD.Model: b"Pixel 9 Pro",
            piexif.ImageIFD.Software: b"HDR+ 1.0.712345678zd",
            piexif.ImageIFD.DateTime: b"2026:11:10 14:32:07"},
    "Exif": {piexif.ExifIFD.DateTimeOriginal: b"2026:11:10 14:32:07",
             piexif.ExifIFD.OffsetTimeOriginal: b"-06:00",
             piexif.ExifIFD.BodySerialNumber: b"4A281FDAQ00513",
             piexif.ExifIFD.CameraOwnerName: b"Sam Rivera",
             piexif.ExifIFD.LensModel: b"Pixel 9 Pro back camera 6.9mm f/1.68",
             piexif.ExifIFD.ImageUniqueID: b"4f1c0a9e7b2d4c6f8e0a1b2c3d4e5f60",
             piexif.ExifIFD.MakerNote: b"HDRP\x03" + bytes(range(96))},
    "GPS": {piexif.GPSIFD.GPSLatitudeRef: b"N", piexif.GPSIFD.GPSLatitude: ((29, 1), (33, 1), (1872, 100)),
            piexif.GPSIFD.GPSLongitudeRef: b"W", piexif.GPSIFD.GPSLongitude: ((95, 1), (5, 1), (5316, 100)),
            piexif.GPSIFD.GPSAltitude: (14, 1), piexif.GPSIFD.GPSImgDirection: (118, 1)},
    "1st": {}, "thumbnail": tb.getvalue(),
}
mp4 = struct.pack(">I", 24) + b"ftypmp42" + b"\x00" * 12 + b"\x00\x00\x00\x08mdat" + os.urandom(4000)
xmp = (b'<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">'
       b'<rdf:Description xmlns:GCamera="http://ns.google.com/photos/1.0/camera/" '
       b'xmlns:Container="http://ns.google.com/photos/1.0/container/" '
       b'xmlns:Item="http://ns.google.com/photos/1.0/container/item/" '
       b'GCamera:MotionPhoto="1" GCamera:MotionPhotoVersion="1" GCamera:MotionPhotoPresentationTimestampUs="733000">'
       b'<Container:Directory><rdf:Seq>'
       b'<rdf:li rdf:parseType="Resource"><Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary"/></rdf:li>'
       b'<rdf:li rdf:parseType="Resource"><Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="'
       + str(len(mp4)).encode() + b'"/></rdf:li>'
       b'</rdf:Seq></Container:Directory></rdf:Description></rdf:RDF></x:xmpmeta>')

buf = io.BytesIO()
img.save(buf, "JPEG", exif=piexif.dump(exif), quality=92)
data = buf.getvalue()
data = data[:2] + seg(0xE1, b"http://ns.adobe.com/xap/1.0/\x00" + xmp) + data[2:]
path = os.path.join(OUT, "PXL_20261110_203207431.MP.jpg")
open(path, "wb").write(data + mp4)
print(path, len(data) + len(mp4))
