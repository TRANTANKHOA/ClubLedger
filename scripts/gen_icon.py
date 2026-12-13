#!/usr/bin/env python3
"""Generate the ClubLedger crest glyph: shield + coin with ledger lines.

Two pigment variants (same geometry):
  night — light shield (#F8FAFC) for the launcher gradient and dark surfaces
  day   — ink-navy shield (#0A2540) for light surfaces (docs site)

Outputs (sizes in px):
  app/src/main/res/drawable-{mdpi..xxxhdpi}/ic_club_icon[_day].png  66..264
  docs/ic_club_icon.png (day, 512), docs/favicon.png (64, on gradient)

2x supersampled, stdlib only. Re-run after editing geometry/colors.
"""
import shutil
import struct
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
BASE = 512
SS = 2  # supersample factor

NIGHT = {"shield": (0xF8, 0xFA, 0xFC), "day": False}
DAY = {"shield": (0x0A, 0x25, 0x40), "day": True}
COIN = (0xD9, 0x77, 0x06)
RING = (0xB4, 0x53, 0x09)

# Shield pentagon (with 14px chamfers), coin + ring + two ledger bars.
SHIELD = [(146, 96), (366, 96), (366, 286), (256, 448), (146, 286)]
CHAMFER = 14
COIN_C, COIN_R = (256, 238), 84
RING_R, RING_W = 60, 13
BARS = [(58, 13, 232), (58, 13, 258)]  # w, h, y — centered on x=256


def chamfer(pts, c):
    """Cut each vertex into two points offset c along its adjacent edges."""
    import math

    def toward(a, b, d):
        dx, dy = b[0] - a[0], b[1] - a[1]
        L = math.hypot(dx, dy)
        return (a[0] + dx / L * d, a[1] + dy / L * d)

    out = []
    n = len(pts)
    for i, (x, y) in enumerate(pts):
        prev, nxt = pts[i - 1], pts[(i + 1) % n]
        out.append(toward((x, y), prev, c))
        out.append(toward((x, y), nxt, c))
    return out


def rasterize(variant, size):
    """Return size×size RGBA rows for the glyph."""
    poly = chamfer(SHIELD, CHAMFER)
    scale = size / BASE
    poly = [(x * scale * SS, y * scale * SS) for x, y in poly]
    cc = (COIN_C[0] * scale * SS, COIN_C[1] * scale * SS)
    cr, rr, rw = COIN_R * scale * SS, RING_R * scale * SS, RING_W * scale * SS / 2
    bars = [(256 * scale * SS - w * scale * SS / 2, y * scale * SS,
             w * scale * SS, h * scale * SS) for w, h, y in BARS]
    shield_col = variant["shield"]

    W = size * SS
    rows = []
    ys = [p[1] for p in poly]
    for py in range(W):
        # polygon x-crossings (even-odd)
        xs = []
        n = len(poly)
        for i in range(n):
            x1, y1 = poly[i]
            x2, y2 = poly[(i + 1) % n]
            if y1 == y2:
                continue
            if min(y1, y2) <= py < max(y1, y2) or min(y1, y2) < py <= max(y1, y2):
                t = (py - y1) / (y2 - y1)
                xs.append(x1 + t * (x2 - x1))
        xs.sort()
        row = bytearray()
        for px in range(W):
            inside_shield = any(xs[i] <= px < xs[i + 1] for i in range(0, len(xs) - 1, 2))
            d = ((px - cc[0]) ** 2 + (py - cc[1]) ** 2) ** 0.5
            in_coin = d <= cr
            in_ring = abs(d - rr) <= rw
            in_bar = any(bx <= px < bx + bw and by <= py < by + bh for bx, by, bw, bh in bars)
            if in_coin and in_bar:
                col, a = shield_col, 255
            elif in_coin and in_ring:
                col, a = RING, 255
            elif in_coin:
                col, a = COIN, 255
            elif inside_shield:
                col, a = shield_col, 255
            else:
                col, a = (0, 0, 0), 0
            row += bytes((col[0], col[1], col[2], a))
        rows.append(bytes(row))

    # downsample SS×SS → size
    out = []
    for y in range(size):
        row = bytearray()
        for x in range(size):
            r = g = b = a = 0
            for dy in range(SS):
                for dx in range(SS):
                    i = (x * SS + dx) * 4
                    px = rows[y * SS + dy][i:i + 4]
                    pa = px[3]
                    r += px[0] * pa
                    g += px[1] * pa
                    b += px[2] * pa
                    a += pa
            if a:
                row += bytes((r // a, g // a, b // a, a // (SS * SS)))
            else:
                row += bytes((0, 0, 0, 0))
        out.append(bytes(row))
    return out


def write_png(path, rows):
    h = len(rows)
    w = len(rows[0]) // 4
    raw = b"".join(b"\x00" + r for r in rows)

    def chunk(tag, data):
        c = tag + data
        return struct.pack(">I", len(data)) + c + struct.pack(">I", zlib.crc32(c))

    png = (b"\x89PNG\r\n\x1a\n"
           + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0))
           + chunk(b"IDAT", zlib.compress(raw, 9))
           + chunk(b"IEND", b""))
    Path(path).write_bytes(png)


def gradient_bg(size, stops):
    """Vertical navy→emerald gradient RGBA rows (launcher/favicon background)."""
    rows = []
    for y in range(size):
        t = y / max(size - 1, 1)
        for i in range(len(stops) - 1):
            t0, c0 = stops[i]
            t1, c1 = stops[i + 1]
            if t0 <= t <= t1:
                k = (t - t0) / max(t1 - t0, 1e-9)
                col = tuple(round(a + (b - a) * k) for a, b in zip(c0, c1))
                break
        else:
            col = stops[-1][1]
        rows.append(bytes(col + (255,)) * size)
    return rows


def composite(bg_rows, glyph_rows):
    out = []
    for bg, fg in zip(bg_rows, glyph_rows):
        row = bytearray(bg)
        for i in range(0, len(fg), 4):
            a = fg[i + 3]
            if a:
                for c in range(3):
                    row[i + c] = (fg[i + c] * a + row[i + c] * (255 - a)) // 255
                row[i + 3] = 255
        out.append(bytes(row))
    return out


def main():
    densities = {"mdpi": 66, "hdpi": 99, "xhdpi": 132, "xxhdpi": 198, "xxxhdpi": 264}
    for variant, stem in ((NIGHT, "ic_club_icon"), (DAY, "ic_club_icon_day")):
        for dpi, size in densities.items():
            d = ROOT / f"app/src/main/res/drawable-{dpi}"
            d.mkdir(parents=True, exist_ok=True)
            write_png(d / f"{stem}.png", rasterize(variant, size))
    # docs: day 512 + favicon on the launcher gradient
    write_png(ROOT / "docs/ic_club_icon.png", rasterize(DAY, 512))
    grad = gradient_bg(64, [(0.0, (0x0A, 0x25, 0x40)), (0.5, (0x00, 0x69, 0x5C)), (1.0, (0x00, 0x4D, 0x40))])
    write_png(ROOT / "docs/favicon.png", composite(grad, rasterize(NIGHT, 64)))
    # launcher foreground keeps referencing @drawable/ic_club_icon (night)
    old_jpg = ROOT / "app/src/main/res/drawable/ic_club_icon.jpg"
    if old_jpg.exists():
        shutil.move(old_jpg, "/tmp/ic_club_icon.jpg.bak")
    print("icons written; old jpg moved to /tmp backup")


if __name__ == "__main__":
    main()
