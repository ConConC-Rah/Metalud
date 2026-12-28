"""Save an APK's launcher icon as a PNG: python3 apk_icon.py <aapt2> <app.apk> <out.png>

Newer apps (Unity games too) point their icon at an XML "adaptive icon", so look through
every image behind it: a normal PNG/WebP if there is one, else background + foreground.
Exits 1 if the icon has no images (drawn with vectors only).
"""
import io, re, subprocess, sys, zipfile
from PIL import Image

aapt, apk, out = sys.argv[1:4]


def dump(*args):
    return subprocess.run([aapt, "dump", *args], capture_output=True, text=True, errors="replace").stdout


files, colors, rid = {}, {}, None   # resource id -> file paths / colour
for line in dump("resources", apk).splitlines():
    m = re.match(r"\s+resource (0x[0-9a-f]+) ", line)
    if m:
        rid = int(m[1], 16)
    m = re.search(r"\(file\) (\S+)", line)
    if m and rid:
        files.setdefault(rid, []).append(m[1])
    m = re.search(r"\) #([0-9a-f]{8})\s*$", line)
    if m and rid:
        colors.setdefault(rid, m[1])

manifest = dump("xmltree", "--file", "AndroidManifest.xml", apk)
app = manifest[manifest.find("E: application"):]
m = re.search(r":icon\(0x01010002\)=@(0x[0-9a-f]+)", app)
if not m:
    sys.exit("No icon in the manifest")
icon = int(m[1], 16)
z = zipfile.ZipFile(apk)


def biggest(rid):
    best = None
    for f in files.get(rid, []):
        if f.endswith(".xml"):
            continue
        try:
            im = Image.open(io.BytesIO(z.read(f))).convert("RGBA")
        except Exception:
            continue
        if best is None or im.width > best.width:
            best = im
    return best


def layer(xml, name):
    part = xml[xml.find("E: " + name):] if "E: " + name in xml else ""
    m = re.search(r":drawable\(0x01010199\)=(?:@(0x[0-9a-f]+)|#([0-9a-f]{8}))", part)
    if not m:
        return None
    rid = int(m[1], 16) if m[1] else None
    im = biggest(rid) if rid else None
    color = m[2] or colors.get(rid)
    if im is None and color:
        a, r, g, b = bytes.fromhex(color)
        im = Image.new("RGBA", (432, 432), (r, g, b, a))
    return im


result = biggest(icon)
if result is None or result.width < 192:
    for f in files.get(icon, []):
        if not f.endswith(".xml"):
            continue
        xml = dump("xmltree", "--file", f, apk)
        fg, bg = layer(xml, "foreground"), layer(xml, "background")
        if fg is None:
            continue
        canvas = Image.new("RGBA", (432, 432), (0, 0, 0, 255))
        for im in (bg, fg):
            if im is not None:
                canvas.alpha_composite(im.resize((432, 432), Image.LANCZOS))
        result = canvas.crop((72, 72, 360, 360))   # launchers show the middle two thirds
        break
if result is None:
    sys.exit("The icon has no images")
if result.width > 512:
    result = result.resize((512, 512), Image.LANCZOS)
result.save(out, "PNG")
print("icon", result.size)
