"""Play feature graphic (1024x500) from the review screenshot that ScreenshotTest renders.
Usage: ./gradlew :app:testDebugUnitTest --tests '*ScreenshotTest*' && fixtures-src/.venv/bin/python -I fixtures-src/make_feature_graphic.py
"""
import os
from PIL import Image, ImageDraw, ImageFont

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
SHOTS = os.path.join(ROOT, "app/build/screenshots")
BG, TEXT, ACCENT, MUTED = (13, 13, 15), (244, 241, 234), (255, 138, 31), (160, 156, 150)
FONT = "/System/Library/Fonts/Avenir Next.ttc"


def font(size, index):  # Avenir Next.ttc: 0 Bold, 2 Demi Bold, 7 Regular
    return ImageFont.truetype(FONT, size, index=index)


W, H = 1024, 500
img = Image.new("RGB", (W, H), BG)
d = ImageDraw.Draw(img)

# Phone on the right: the review screen's top (photo + verdict), rounded, slightly cropped by the edge.
shot = Image.open(os.path.join(SHOTS, "2_review.png")).convert("RGB")
crop = shot.crop((0, 180, shot.width, 180 + int(shot.width * 0.97)))  # down to the severity chips
pw = 380
phone = crop.resize((pw, int(crop.height * pw / crop.width)), Image.LANCZOS)
mask = Image.new("L", phone.size, 0)
ImageDraw.Draw(mask).rounded_rectangle((0, 0, phone.width, phone.height), 28, fill=255)
px, py = W - pw - 48, (H - phone.height) // 2
d.rounded_rectangle((px - 6, py - 6, px + pw + 6, py + phone.height + 6), 32, fill=(42, 42, 46))
img.paste(phone, (px, py), mask)

x = 60
d.text((x, 70), "unredact", font=font(26, 2), fill=MUTED)
d.text((x, 130), "See what your", font=font(54, 0), fill=TEXT)
d.text((x, 192), "photos give away.", font=font(54, 0), fill=TEXT)
# "give away." in accent, re-drawn over the white
pre = d.textlength("photos ", font=font(54, 0))
d.text((x + pre, 192), "give away.", font=font(54, 0), fill=ACCENT)
d.text((x, 254), "Then scrub it.", font=font(54, 0), fill=TEXT)
d.text((x, 350), "GPS, serials, hidden video, faces.", font=font(24, 7), fill=MUTED)
d.text((x, 384), "Fully offline. No internet permission.", font=font(24, 7), fill=MUTED)

out = os.path.join(ROOT, "store", "feature_graphic_1024x500.png")
img.save(out)
print(out)
