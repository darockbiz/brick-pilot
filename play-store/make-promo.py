"""Run: py play-store/make-promo.py play-store/captures play-store/captures play-store/screenshots`nBuilds 1920x1080 Play Store screenshots with a headline next to / above a real app capture."""
import sys
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont, ImageFilter

shots = Path(sys.argv[1])
old = Path(sys.argv[2])
out = Path(sys.argv[3])
out.mkdir(parents=True, exist_ok=True)

W, H = 1920, 1080
AMBER = (255, 193, 7)
WHITE = (245, 247, 250)
GREY = (170, 180, 196)
F = "C:/Windows/Fonts/"
black = lambda s: ImageFont.truetype(F + "seguibl.ttf", s)
bold = lambda s: ImageFont.truetype(F + "segoeuib.ttf", s)
reg = lambda s: ImageFont.truetype(F + "segoeui.ttf", s)


def background():
    img = Image.new("RGB", (W, H))
    top, bottom = (22, 36, 66), (9, 12, 20)
    d = ImageDraw.Draw(img)
    for y in range(H):
        t = y / H
        d.line([(0, y), (W, y)], fill=tuple(int(a + (b - a) * t) for a, b in zip(top, bottom)))
    # A soft amber glow behind the device
    glow = Image.new("L", (W, H), 0)
    ImageDraw.Draw(glow).ellipse([1000, 150, 1900, 1050], fill=70)
    glow = glow.filter(ImageFilter.GaussianBlur(160))
    img.paste(Image.new("RGB", (W, H), (255, 170, 30)), (0, 0), glow)
    return img


def wrap(d, text, font, width):
    lines, cur = [], ""
    for w in text.split():
        t = (cur + " " + w).strip()
        if d.textlength(t, font=font) <= width:
            cur = t
        else:
            lines.append(cur)
            cur = w
    lines.append(cur)
    return lines


def framed(shot, max_w, max_h, radius=36):
    s = min(max_w / shot.width, max_h / shot.height)
    shot = shot.resize((int(shot.width * s), int(shot.height * s)), Image.LANCZOS)
    mask = Image.new("L", shot.size, 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, shot.width - 1, shot.height - 1], radius, fill=255)
    pad = 14
    frame = Image.new("RGBA", (shot.width + 2 * pad, shot.height + 2 * pad), (0, 0, 0, 0))
    ImageDraw.Draw(frame).rounded_rectangle([0, 0, frame.width - 1, frame.height - 1], radius + pad, fill=(30, 34, 44, 255), outline=(70, 78, 96, 255), width=3)
    frame.paste(shot, (pad, pad), mask)
    return frame


def shadow_paste(img, frame, x, y):
    sh = Image.new("RGBA", img.size, (0, 0, 0, 0))
    ImageDraw.Draw(sh).rounded_rectangle([x + 10, y + 24, x + frame.width + 10, y + frame.height + 24], 50, fill=(0, 0, 0, 150))
    sh = sh.filter(ImageFilter.GaussianBlur(28))
    img.paste(sh, (0, 0), sh)
    img.paste(frame, (x, y), frame)


def text_block(d, x, y, width, kicker, headline, sub, badge=None):
    d.text((x, y), kicker, font=bold(34), fill=AMBER)
    y += 62
    for line in wrap(d, headline, black(86), width):
        d.text((x, y), line, font=black(86), fill=WHITE)
        y += 100
    y += 18
    for line in wrap(d, sub, reg(40), width):
        d.text((x, y), line, font=reg(40), fill=GREY)
        y += 54
    if badge:
        y += 34
        f = bold(34)
        tw = d.textlength(badge, font=f)
        d.rounded_rectangle([x, y, x + tw + 56, y + 70], 35, fill=AMBER)
        d.text((x + 28, y + 12), badge, font=f, fill=(20, 22, 30))


def side(name, shot, kicker, headline, sub, badge=None):
    img = background()
    d = ImageDraw.Draw(img)
    frame = framed(shot, 1000, 960)
    fx = 1920 - 90 - frame.width
    shadow_paste(img, frame, fx, (H - frame.height) // 2)
    tw = fx - 90 - 80
    # Vertically centre the text block roughly
    text_block(d, 90, 300, tw, kicker, headline, sub, badge)
    img.save(out / name, optimize=True)


def stacked(name, shot, kicker, headline, sub, badge=None):
    img = background()
    d = ImageDraw.Draw(img)
    d.text((90, 70), kicker, font=bold(34), fill=AMBER)
    d.text((90, 118), headline, font=black(76), fill=WHITE)
    sub_x = 90
    d.text((sub_x, 222), sub, font=reg(38), fill=GREY)
    if badge:
        f = bold(32)
        tw = d.textlength(badge, font=f)
        d.rounded_rectangle([W - 90 - tw - 56, 80, W - 90, 146], 33, fill=AMBER)
        d.text((W - 90 - tw - 28, 91), badge, font=f, fill=(20, 22, 30))
    frame = framed(shot, 1700, 1080 - 310 - 50)
    shadow_paste(img, frame, (W - frame.width) // 2, 310)
    img.save(out / name, optimize=True)


# 1. Line following: the camera view from a real run on parquet, without the old status overlay
line = Image.open(old / "line-camera-old.png").convert("RGB").crop((521, 240, 1621, 876))
stacked("01-line.png", line, "AUTOPILOT", "Your phone becomes the robot's brain",
        "Stick black tape on the floor. The robot sees it and follows it, curves included.", "FREE · NO ADS")

# 2. Remote control (CaDA tracks), status pill hidden
remote = Image.open(shots / "04-remote-cada.png").convert("RGB").crop((88, 0, 2400, 1080))
bg = remote.getpixel((800, 300))
ImageDraw.Draw(remote).rectangle([872, 25, 1442, 200], fill=bg)
stacked("02-remote.png", remote, "REMOTE CONTROL", "Drive it like an RC car",
        "One thumb per motor. Let go and it stops. Steering cars get a real steering slider.")

# 3. Controllers
ctrl = Image.open(shots / "01-controller.png").convert("RGB").crop((0, 88, 1080, 2400))
side("03-controllers.png", ctrl, "LEGO® & CaDA", "Works with the robot you already have",
     "LEGO® Technic, Powered Up and BOOST hubs, plus CaDA C83001, C83002 and C83003 robots.")

# 4. Car types
cars = Image.open(shots / "02-cartype.png").convert("RGB").crop((0, 88, 1080, 2400))
side("04-cars.png", cars, "ANY BUILD", "Wheels, steering or tracks",
     "Pick your chassis once. A steering car calibrates its own steering on every connect.")

print("ok")
