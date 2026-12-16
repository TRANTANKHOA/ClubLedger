#!/usr/bin/env python3
"""Generate the ClubLedger ledger-paper texture tiles.

Light theme gets dark slate grain; dark theme gets warm-light grain. The tile
is alpha-baked (transparent PNG) so it composites over any surface color:
short directional fibers (banknote feel) + faint vertical chain lines
(laid-ledger paper signature), both torus-wrapped for seamlessness.

768px @3x (renders at 256 CSS px / 256dp), max alpha ~7% — the zero-cost
static-tile mechanism (single paint, no layers/filters).

Outputs: app/src/main/res/drawable-nodpi/tex_ledger{,_light}.png
         docs/tex_ledger.png (dark-pigment, for the light docs pages)
Re-run after editing constants.
"""
import random
import struct
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
N = 768          # tile size @3x
S = 3            # css-size multiplier (768/256)
SEED_DARK = 4    # light-theme grain (dark pigment)
SEED_LIGHT = 11  # dark-theme grain (light pigment)

FIBERS = (N * N) // 2600   # fiber count
FIBER_LEN = (N // 52, N // 18)
FIBER_W = 1.4 * S
FIBER_MAX_A = 22
CHAIN_EVERY = 42 * S // 3  # chain-line spacing ~42 css px
CHAIN_A = 7
PIT = (N * N) // 5200      # sparse micro-pits
PIT_A = 14


def render(pigment, seed):
    """Ledger paper (RETIRED pick 2026-12-16: user preferred travertine)."""
    rnd = random.Random(seed)
    px = bytearray(N * N)  # alpha map

    def plot(x, y, a):
        if 0 <= x < N and 0 <= y < N:
            i = y * N + x
            v = int(a)
            if v > px[i]:
                px[i] = v

    # Fibers: short strokes at a shallow angle, torus-wrapped.
    for _ in range(FIBERS):
        x0 = rnd.uniform(0, N)
        y0 = rnd.uniform(0, N)
        L = rnd.uniform(*FIBER_LEN)
        ang = rnd.uniform(-0.35, 0.35) + 0.12  # mostly-horizontal drift
        ca, sa = __import__("math").cos(ang), __import__("math").sin(ang)
        a = (rnd.random() ** 2.2) * FIBER_MAX_A  # triangular falloff
        steps = int(L)
        for s in range(steps):
            t = s / max(steps - 1, 1)
            fade = a * (1 - abs(2 * t - 1))  # taper at both ends
            x = (x0 + ca * (t - 0.5) * L) % N
            y = (y0 + sa * (t - 0.5) * L) % N
            for o in (-1, 0, 1):  # ~1.4px soft width via 3 taps
                plot(int(x) % N, int(y + o * FIBER_W / 2) % N, fade if o == 0 else fade * 0.4)

    # Chain lines: faint vertical rules every CHAIN_EVERY px (laid paper).
    for cx in range(0, N, CHAIN_EVERY):
        wobble = rnd.uniform(0, 2.0) * S
        for y in range(N):
            x = int(cx + wobble * __import__("math").sin(y / N * 2 * 3.14159 * 2))
            for dx in (-1, 0, 1):
                plot((x + dx) % N, y, CHAIN_A if dx == 0 else CHAIN_A * 0.5)

    # Sparse micro-pits for tooth.
    for _ in range(PIT):
        x, y = int(rnd.uniform(0, N)), int(rnd.uniform(0, N))
        plot(x, y, PIT_A)

    # Encode RGBA (pigment RGB, alpha map) with horizontal filter.
    r, g, b = pigment
    rows = []
    for y in range(N):
        row = bytearray()
        prev = bytearray((0, 0, 0, 0))
        for x in range(N):
            cur = bytearray((r, g, b, px[y * N + x]))
            f = bytearray((cur[i] - prev[i]) & 0xFF for i in range(4))
            row += f
            prev = cur
        rows.append(bytes(row))
    return rows


def write_png(path, rows):
    h, stride = len(rows), len(rows[0])

    def chunk(tag, data):
        c = tag + data
        return struct.pack(">I", len(data)) + c + struct.pack(">I", zlib.crc32(c))

    png = (b"\x89PNG\r\n\x1a\n"
           + chunk(b"IHDR", struct.pack(">IIBBBBB", stride // 4, h, 8, 6, 0, 0, 0))
           + chunk(b"IDAT", zlib.compress(b"".join(b"\x00" + r for r in rows), 9))
           + chunk(b"IEND", b""))
    Path(path).write_bytes(png)


def render_travertine(pigment, seed):
    """Travertine stone (ACTIVE pick since 2026-12-16 — same recipe as
    LivePulse): hairline sine-wander vertical channels, pinpoint pits, and
    integer-frequency sine banding so the tile wraps seamlessly. Alpha-baked,
    max ~18/255."""
    import math
    rnd = random.Random(seed)
    px = bytearray(N * N)

    def plot(x, y, a):
        i = (int(y) % N) * N + (int(x) % N)
        v = int(a)
        if v > px[i]:
            px[i] = v

    # Channels: N^2/380 hairline vertical strokes, sine wander with integer
    # frequency k (period divides N -> seamless), stroke ~1.4 css px wide.
    channels = (N * N) // 380
    for _ in range(channels):
        x0 = rnd.uniform(0, N)
        y0 = rnd.uniform(0, N)
        L = rnd.uniform(N / 16, N / 5)
        k = rnd.randint(2, 5)                 # wander cycles over period N
        phase = rnd.uniform(0, 2 * math.pi)
        amp = rnd.uniform(2.5, 6.0) * S / 3   # ~2.5-6 css px
        alpha = rnd.uniform(3, 9)
        steps = int(L)
        for s in range(steps):
            t = s / max(steps - 1, 1)
            y = y0 + (t - 0.5) * L
            x = x0 + amp * math.sin(2 * math.pi * k * y / N + phase)
            fade = alpha * (1 - abs(2 * t - 1)) * 0.6 + alpha * 0.4
            w = 1.4 * S / 3
            plot(x, y, fade)
            plot(x + w / 2, y, fade * 0.45)
            plot(x - w / 2, y, fade * 0.45)

    # Pinpoint pits.
    for _ in range((N * N) // 3600):
        plot(rnd.uniform(0, N), rnd.uniform(0, N), rnd.uniform(8, 16))

    # Integer-frequency sine banding (amps 1.6 / 1.1), clamped faint.
    for y in range(N):
        for x in range(N):
            band = 1.6 * math.sin(2 * math.pi * 3 * y / N) + 1.1 * math.sin(2 * math.pi * 2 * x / N)
            if band > 0:
                i = y * N + x
                v = int(band)
                if v > px[i]:
                    px[i] = v
    # Clamp ceiling.
    for i in range(N * N):
        if px[i] > 18:
            px[i] = 18

    r, g, b = pigment
    rows = []
    for y in range(N):
        row = bytearray()
        prev = bytearray((0, 0, 0, 0))
        for x in range(N):
            cur = bytearray((r, g, b, px[y * N + x]))
            row += bytearray((cur[i] - prev[i]) & 0xFF for i in range(4))
            prev = cur
        rows.append(bytes(row))
    return rows



def render_ledger_v2(pigment, seed):
    """Laid ledger paper, v2 (finer execution of the same idea):

    - fine laid lines (the close horizontal rules of laid paper),
    - sparse soft chain bands (the widely spaced vertical chain lines),
    - dense short curled fibers (banknote mottling),
    - paper-formation cloudiness (2-octave wrapped value noise),
    all rendered 2x-supersampled inside the tile, alpha-baked, clamped ~5%.
    """
    import math
    rnd = random.Random(seed)
    SS = 2                      # internal supersampling
    W = N * SS                  # internal canvas
    px = bytearray(W * W)

    def plot(x, y, a):
        i = (int(y) % W) * W + (int(x) % W)
        v = int(a)
        if v > px[i]:
            px[i] = v

    # --- laid lines: 96 close horizontal rules (every 8 internal px = 1.33 css px @3x/SS2) ---
    for row in range(96):
        y0 = row * W / 96
        strength = rnd.uniform(0.7, 1.15)
        phase = rnd.uniform(0, 2 * math.pi)
        for x in range(W):
            a = 2.2 * strength * (0.75 + 0.25 * math.sin(2 * math.pi * 2 * x / W + phase))
            for dy in range(-5, 6):
                w = 1 - abs(dy) / 5.5
                plot(x, y0 + dy, a * w)

    # --- chain bands: 4 vertical, wide and whisper-soft ---
    for c in range(4):
        x0 = c * W / 4 + W / 8          # offset from tile edge
        strength = rnd.uniform(0.8, 1.2)
        phase = rnd.uniform(0, 2 * math.pi)
        for y in range(W):
            a = 4.5 * strength * (0.7 + 0.3 * math.sin(2 * math.pi * 3 * y / W + phase))
            for dx in range(-13, 14):
                w = 1 - abs(dx) / 14
                plot(x0 + dx, y, a * w * w)

    # --- fibers: dense, short, curled; banknote mottling ---
    for _ in range(3600):
        x0 = rnd.uniform(0, W)
        y0 = rnd.uniform(0, W)
        L = rnd.uniform(30, 96)          # 5-16 css px
        ang = rnd.uniform(0, 2 * math.pi)
        curl = rnd.uniform(-0.6, 0.6)
        a = 2 + (rnd.random() ** 2) * 6  # 2..8, triangular — light tan flecks
        steps = int(L)
        for s in range(steps):
            t = s / max(steps - 1, 1)
            fade = a * (1 - abs(2 * t - 1))
            th = ang + curl * t
            x = x0 + math.cos(th) * (t - 0.5) * L - math.sin(th) * 0.5 * curl * t * L * 0.15
            y = y0 + math.sin(th) * (t - 0.5) * L + math.cos(th) * 0.5 * curl * t * L * 0.15
            plot(x, y, fade)
            plot(x + 1, y, fade * 0.5)
            plot(x, y + 1, fade * 0.5)

    # --- formation cloud: 2-octave wrapped lattice noise ---
    def lattice_noise(cells, amp, offset_seed):
        r2 = random.Random(offset_seed)
        g = [[r2.uniform(-1, 1) for _ in range(cells)] for _ in range(cells)]
        cs = W / cells
        for y in range(0, W, 2):          # stride 2: cloud is low-frequency
            fy = y / cs
            y0c = int(fy) % cells
            ty = fy - int(fy)
            ty = ty * ty * (3 - 2 * ty)
            for x in range(0, W, 2):
                fx = x / cs
                x0c = int(fx) % cells
                tx = fx - int(fx)
                tx = tx * tx * (3 - 2 * tx)
                v = (g[y0c][x0c] * (1 - tx) * (1 - ty) + g[y0c][(x0c + 1) % cells] * tx * (1 - ty)
                     + g[(y0c + 1) % cells][x0c] * (1 - tx) * ty + g[(y0c + 1) % cells][(x0c + 1) % cells] * tx * ty)
                if v > 0:
                    for oy in (0, 1):
                        for ox in (0, 1):
                            plot(x + ox, y + oy, v * amp)

    lattice_noise(6, 2.6, seed * 7 + 1)
    lattice_noise(12, 1.6, seed * 7 + 2)

    # clamp + 2x downsample into final tile
    out = bytearray(N * N)
    for y in range(N):
        for x in range(N):
            s = 0
            for dy in range(SS):
                for dx in range(SS):
                    v = px[(y * SS + dy) * W + x * SS + dx]
                    if v > 12:
                        v = 14
                    s += v
            out[y * N + x] = s // (SS * SS)

    r, g, b = pigment
    rows = []
    for y in range(N):
        row = bytearray()
        prev = bytearray((0, 0, 0, 0))
        for x in range(N):
            cur = bytearray((r, g, b, out[y * N + x]))
            row += bytearray((cur[i] - prev[i]) & 0xFF for i in range(4))
            prev = cur
        rows.append(bytes(row))
    return rows


def main():
    nodpi = ROOT / "app/src/main/res/drawable-nodpi"
    nodpi.mkdir(parents=True, exist_ok=True)
    write_png(nodpi / "tex_ledger.png", render_ledger_v2((0xA0, 0x8C, 0x68), SEED_DARK))
    write_png(nodpi / "tex_ledger_light.png", render_ledger_v2((0xE8, 0xDF, 0xC9), SEED_LIGHT))
    # docs site is light-only: serve the dark-pigment tile
    write_png(ROOT / "docs/tex_ledger.png", render_ledger_v2((0xA0, 0x8C, 0x68), SEED_DARK))
    for old in [nodpi / "tex_travertine.png", nodpi / "tex_travertine_light.png", ROOT / "docs/tex_travertine.png"]:
        if old.exists():
            old.unlink()
    print("ledger v2 tiles written; travertine tiles removed")


if __name__ == "__main__":
    main()
