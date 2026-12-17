#!/usr/bin/env python3
"""WCAG contrast audit for ClubLedger's Color.kt pairs (light + dark).

The pair list below mirrors ui/theme/Color.kt. A drift check greps Color.kt
for every hex so a palette edit can't silently invalidate the audit — if a
hex disappears from Color.kt, the audit refuses to run until updated here.

Usage: python3 scripts/text_contrast_audit.py
Exit 1 on any FAIL. "large-ok" = passes only as large text (>=18pt/14pt bold).
"""
import re
import sys
from pathlib import Path

COLOR_KT = Path(__file__).resolve().parents[1] / "app/src/main/java/com/plutusoft/clubledger/ui/theme/Color.kt"

# (label, fg, bg, min_ratio) — min 4.5 normal text, 3.0 large text.
# Container pairs and text-on-surface are normal-text uses; solid accent
# chips (gold buttons) count as large/bold UI.
PAIRS = [
    # ---- light theme ----
    ("L on-primary-container pair", "#003830", "#E0F2F1", 4.5),
    ("L on-secondary-container pair", "#0F172A", "#E8EEF5", 4.5),
    ("L on-gold-container pair", "#78350F", "#FEF3C7", 4.5),
    ("L text-primary on surface", "#0F172A", "#F8F3E3", 4.5),
    ("L text-primary on card", "#0F172A", "#FFFFFF", 4.5),
    ("L text-secondary on surface", "#5F6C7B", "#F8F3E3", 4.5),
    ("L text-muted on surface", "#5F6C7B", "#F8F3E3", 4.5),
    ("L ink-navy on card", "#0A2540", "#FFFFFF", 4.5),
    ("L white on primary-green (btn)", "#FFFFFF", "#00695C", 4.5),
    ("L white on secondary-navy (btn)", "#FFFFFF", "#0A2540", 4.5),
    ("L white on gold-accent (btn)", "#FFFFFF", "#D97706", 3.0),
    ("L gold-accent as text on card", "#D97706", "#FFFFFF", 3.0),
    ("L success on container", "#15803D", "#DCFCE7", 4.5),
    ("L success as text on card", "#15803D", "#FFFFFF", 4.5),
    ("L warning on container", "#B45309", "#FEF3C7", 4.5),
    ("L warning as text on card", "#B45309", "#FFFFFF", 4.5),
    ("L error on container", "#B91C1C", "#FEE2E2", 4.5),
    ("L error as text on card", "#B91C1C", "#FFFFFF", 4.5),
    ("L info on container", "#1D4ED8", "#DBEAFE", 4.5),
    ("L info as text on card", "#1D4ED8", "#FFFFFF", 4.5),
    # ---- dark theme ----
    ("D on-primary-container pair", "#B2DFDB", "#003830", 4.5),
    ("D on-secondary-container pair", "#CBD5E1", "#0A2540", 4.5),
    ("D on-gold-container pair", "#FDE68A", "#3A2A08", 4.5),
    ("D text-primary on surface", "#F8FAFC", "#0F172A", 4.5),
    ("D text-secondary on surface", "#94A3B8", "#0F172A", 4.5),
    ("D text-muted on surface", "#7C8BA1", "#0F172A", 4.5),
    ("D ink-navy on surface", "#A8C3E8", "#0F172A", 4.5),
    ("D primary on surface", "#4DB6AC", "#0F172A", 4.5),
    ("D gold-accent as text on surface", "#D97706", "#0F172A", 3.0),
    ("D success on container", "#86EFAC", "#0B3320", 4.5),
    ("D success as text on surface", "#86EFAC", "#0F172A", 4.5),
    ("D warning on container", "#FCD34D", "#3A2A08", 4.5),
    ("D warning as text on surface", "#FCD34D", "#0F172A", 4.5),
    ("D error on container", "#FCA5A5", "#450A0A", 4.5),
    ("D error as text on surface", "#FCA5A5", "#0F172A", 4.5),
    ("D info on container", "#93C5FD", "#172554", 4.5),
    ("D info as text on surface", "#93C5FD", "#0F172A", 4.5),
    # ---- docs-site tokens (styles.css mirrors these) ----
    ("web text-muted on bg", "#5F6C7B", "#F8F3E3", 4.5),
    ("web sidebar-text on sidebar", "#94A3B8", "#0F172A", 4.5),
]


def luminance(hex_color: str) -> float:
    r, g, b = (int(hex_color[i:i + 2], 16) / 255 for i in (1, 3, 5))
    lin = [c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4 for c in (r, g, b)]
    return 0.2126 * lin[0] + 0.7152 * lin[1] + 0.0722 * lin[2]


def ratio(fg: str, bg: str) -> float:
    l1, l2 = sorted((luminance(fg), luminance(bg)), reverse=True)
    return (l1 + 0.05) / (l2 + 0.05)


def main() -> int:
    kt = COLOR_KT.read_text()
    kt_hexes = {m.upper() for m in re.findall(r"0xFF([0-9A-Fa-f]{6})", kt)}

    drifted = []
    for label, fg, bg, _ in PAIRS:
        for c in (fg, bg):
            if c.upper().lstrip("#") not in kt_hexes:
                drifted.append((label, c))
    if drifted:
        print("DRIFT: hexes not found in Color.kt — update this audit's PAIRS:")
        for label, c in drifted:
            print(f"  {label}: {c}")
        return 2

    fails = 0
    for label, fg, bg, minimum in PAIRS:
        r = ratio(fg, bg)
        status = "PASS" if r >= minimum else "FAIL"
        if r < minimum:
            fails += 1
        note = "" if minimum == 4.5 else " (large-text bar)"
        print(f"{status} {r:5.2f}:1  {label}{note}")
    print(f"\n{len(PAIRS) - fails}/{len(PAIRS)} pass, {fails} fail")
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(main())
