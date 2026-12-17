package com.plutusoft.clubledger.ui.theme

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color

// Theme-dynamic tokens (CL-02): screens import these names directly, so the
// public tokens are getters backed by snapshot state that ClubLedgerTheme
// flips with the system dark setting — every call site re-renders in dark
// mode without per-screen edits. Static light values keep their original
// names with a Light suffix; dark counterparts follow the same contrast
// discipline as LivePulse's status pairs (dark container + light on-text).
private val isDark = mutableStateOf(false)

fun setAppDarkMode(on: Boolean) {
    isDark.value = on
}

// Primary Sports Emerald & Teal Palette
val PrimaryGreen = Color(0xFF00695C)
val PrimaryLight = Color(0xFF00897B)
val PrimaryDark = Color(0xFF004D40)
val PrimaryContainerLight = Color(0xFFE0F2F1)
val OnPrimaryContainerLight = Color(0xFF003830)
val PrimaryContainerDark = Color(0xFF003830)
val OnPrimaryContainerDark = Color(0xFFB2DFDB)
val PrimaryContainer get() = if (isDark.value) PrimaryContainerDark else PrimaryContainerLight
val OnPrimaryContainer get() = if (isDark.value) OnPrimaryContainerDark else OnPrimaryContainerLight

// Secondary Sports Athletic Navy
val SecondaryNavy = Color(0xFF0A2540)
val SecondaryLight = Color(0xFF1E3A8A)
// SecondaryNavy used AS INK (headings, icons, dialog titles): must flip to a
// light steel blue in dark mode or it disappears into dark surfaces.
val InkNavyLight = Color(0xFF0A2540)
val InkNavyDark = Color(0xFFA8C3E8)
val InkNavy get() = if (isDark.value) InkNavyDark else InkNavyLight
val SecondaryContainerLight = Color(0xFFE8EEF5)
val OnSecondaryContainerLight = Color(0xFF0F172A)
val SecondaryContainerDark = Color(0xFF0A2540)
val OnSecondaryContainerDark = Color(0xFFCBD5E1)
val SecondaryContainer get() = if (isDark.value) SecondaryContainerDark else SecondaryContainerLight
val OnSecondaryContainer get() = if (isDark.value) OnSecondaryContainerDark else OnSecondaryContainerLight

// Tertiary Warm Gold / Amber (Treasury & Cash)
val GoldAccent = Color(0xFFD97706)
val GoldContainerLight = Color(0xFFFEF3C7)
val OnGoldContainerLight = Color(0xFF78350F)
val GoldContainerDark = Color(0xFF3A2A08)
val OnGoldContainerDark = Color(0xFFFDE68A)
val GoldContainer get() = if (isDark.value) GoldContainerDark else GoldContainerLight
val OnGoldContainer get() = if (isDark.value) OnGoldContainerDark else OnGoldContainerLight

// Status Colors
val SuccessGreenLight = Color(0xFF15803D)
val SuccessGreenDark = Color(0xFF86EFAC)
val SuccessContainerLight = Color(0xFFDCFCE7)
val SuccessContainerDark = Color(0xFF0B3320)
val WarningAmberLight = Color(0xFFB45309)
val WarningAmberDark = Color(0xFFFCD34D)
val WarningContainerLight = Color(0xFFFEF3C7)
val WarningContainerDark = Color(0xFF3A2A08)
val ErrorRedLight = Color(0xFFB91C1C)
val ErrorRedDark = Color(0xFFFCA5A5)
val ErrorContainerLight = Color(0xFFFEE2E2)
val ErrorContainerDark = Color(0xFF450A0A)
val InfoBlueLight = Color(0xFF1D4ED8)
val InfoBlueDark = Color(0xFF93C5FD)
val InfoContainerLight = Color(0xFFDBEAFE)
val InfoContainerDark = Color(0xFF172554)
val SuccessGreen get() = if (isDark.value) SuccessGreenDark else SuccessGreenLight
val SuccessContainer get() = if (isDark.value) SuccessContainerDark else SuccessContainerLight
val WarningAmber get() = if (isDark.value) WarningAmberDark else WarningAmberLight
val WarningContainer get() = if (isDark.value) WarningContainerDark else WarningContainerLight
val ErrorRed get() = if (isDark.value) ErrorRedDark else ErrorRedLight
val ErrorContainer get() = if (isDark.value) ErrorContainerDark else ErrorContainerLight
val InfoBlue get() = if (isDark.value) InfoBlueDark else InfoBlueLight
val InfoContainer get() = if (isDark.value) InfoContainerDark else InfoContainerLight

// Neutrals & Backgrounds — light theme sits on milky-yellow ledger paper:
// warm cream surface (not cool slate), tan grain, warm-grey secondary text
// (slate-500 fails 4.5:1 on cream; #5F6C7B clears it at 4.83:1).
val SurfaceLightLight = Color(0xFFF8F3E3)
val SurfaceCardLight = Color(0xFFFFFFFF)
val SurfaceBorderLight = Color(0xFFE6DFCC)
val TextPrimaryLight = Color(0xFF0F172A)
val TextSecondaryLight = Color(0xFF5F6C7B)
// WCAG: slate-400 (the old muted) is 2.45:1 on the light surface — nothing
// between slate-400 and slate-500 clears 4.5:1, so muted renders at the
// secondary value; visual hierarchy comes from size/weight at call sites.
val TextMutedLight = Color(0xFF5F6C7B)
val SurfaceLight get() = if (isDark.value) SurfaceDark else SurfaceLightLight
val SurfaceCard get() = if (isDark.value) SurfaceCardDark else SurfaceCardLight
val SurfaceBorder get() = if (isDark.value) SurfaceBorderDark else SurfaceBorderLight
val TextPrimary get() = if (isDark.value) TextPrimaryDark else TextPrimaryLight
val TextSecondary get() = if (isDark.value) TextSecondaryDark else TextSecondaryLight
val TextMuted get() = if (isDark.value) TextMutedDark else TextMutedLight

// Accents on navy/dark surfaces (used in both light and dark themes)
val TextOnDark = Color(0xFFCBD5E1)
val SuccessOnDark = Color(0xFF86EFAC)
val SurfaceAltLight = Color(0xFFF2ECDC)
val SurfaceAltDark = Color(0xFF263449)
val SurfaceAlt get() = if (isDark.value) SurfaceAltDark else SurfaceAltLight

// Dark Palette
val PrimaryDarkTheme = Color(0xFF4DB6AC)
val SurfaceDark = Color(0xFF0F172A)
val SurfaceCardDark = Color(0xFF1E293B)
val SurfaceBorderDark = Color(0xFF334155)
val TextPrimaryDark = Color(0xFFF8FAFC)
val TextSecondaryDark = Color(0xFF94A3B8)
val TextMutedDark = Color(0xFF7C8BA1)
