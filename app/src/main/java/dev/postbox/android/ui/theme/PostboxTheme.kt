package dev.postbox.android.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import dev.postbox.android.data.ProviderKind
import dev.postbox.android.data.ThemeMode
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

const val LINK_ON_DARK = 0x93C5FD
const val LINK_ON_LIGHT = 0x2563EB
const val HUB_ONLINE = 0x22C55E
const val ARCHIVE_SWIPE = 0x15803D
const val ARCHIVE_SWIPE_FOREGROUND = 0xFFFFFF
const val ARCHIVED_ROW_FOREGROUND_WEIGHT = 180
const val WCAG_AA = 4.5

data class PostboxPalette(
    val background: Int,
    val foreground: Int,
    val sidebar: Int,
    val card: Int,
    val popover: Int,
    val primary: Int,
    val primaryForeground: Int,
    val secondary: Int,
    val muted: Int,
    val mutedForeground: Int,
    val accent: Int,
    val border: Int,
    val ring: Int,
    val destructive: Int,
    val bubbleOutgoing: Int,
    val bubbleOutgoingForeground: Int,
    val bubbleOutgoingMuted: Int,
    val bubbleIncoming: Int,
    val selectionFill: Int,
    val selectionForeground: Int,
    val draftForeground: Int,
    val link: Int,
) {
    val surfaces: Map<String, Int>
        get() = linkedMapOf(
            "background" to background,
            "sidebar" to sidebar,
            "card" to card,
            "popover" to popover,
            "secondary" to secondary,
            "muted" to muted,
            "accent" to accent,
            "bubble_incoming" to bubbleIncoming,
        )

    val texts: Map<String, Int>
        get() = linkedMapOf(
            "foreground" to foreground,
            "muted_foreground" to mutedForeground,
            "primary" to primary,
            "destructive" to destructive,
            "draft_foreground" to draftForeground,
        )

    fun draftColor(bg: Int): Int = if (Wcag.contrastRatio(primary, bg) >= WCAG_AA) primary else foreground

    fun linkColor(bg: Int): Int =
        listOf(link, LINK_ON_DARK, LINK_ON_LIGHT).firstOrNull { Wcag.contrastRatio(it, bg) >= WCAG_AA }
            ?: foreground
}

object PostboxPalettes {
    val ZincDark = PostboxPalette(
        background = 0x09090B,
        foreground = 0xFAFAFA,
        sidebar = 0x0C0C0F,
        card = 0x111114,
        popover = 0x111114,
        primary = 0xFAFAFA,
        primaryForeground = 0x18181B,
        secondary = 0x18181B,
        muted = 0x18181B,
        mutedForeground = 0xA1A1AA,
        accent = 0x27272A,
        border = 0x27272A,
        ring = 0xD4D4D8,
        destructive = 0xF87171,
        bubbleOutgoing = 0x27272A,
        bubbleOutgoingForeground = 0xFAFAFA,
        bubbleOutgoingMuted = 0xA1A1AA,
        bubbleIncoming = 0x141417,
        selectionFill = 0xFAFAFA,
        selectionForeground = 0x18181B,
        draftForeground = 0xFAFAFA,
        link = LINK_ON_DARK,
    )

    val Amoled = PostboxPalette(
        background = 0x000000,
        foreground = 0xFAFAFA,
        sidebar = 0x050506,
        card = 0x0A0A0C,
        popover = 0x0A0A0C,
        primary = 0xFAFAFA,
        primaryForeground = 0x000000,
        secondary = 0x121215,
        muted = 0x121215,
        mutedForeground = 0xA1A1AA,
        accent = 0x1F1F23,
        border = 0x222226,
        ring = 0xD4D4D8,
        destructive = 0xF87171,
        bubbleOutgoing = 0x1F1F24,
        bubbleOutgoingForeground = 0xFAFAFA,
        bubbleOutgoingMuted = 0xA1A1AA,
        bubbleIncoming = 0x0D0D10,
        selectionFill = 0xFAFAFA,
        selectionForeground = 0x000000,
        draftForeground = 0xFAFAFA,
        link = LINK_ON_DARK,
    )

    val Light = PostboxPalette(
        background = 0xFFFFFF,
        foreground = 0x09090B,
        sidebar = 0xFAFAFA,
        card = 0xFFFFFF,
        popover = 0xFFFFFF,
        primary = 0x18181B,
        primaryForeground = 0xFAFAFA,
        secondary = 0xF4F4F5,
        muted = 0xF4F4F5,
        mutedForeground = 0x52525B,
        accent = 0xF4F4F5,
        border = 0xE4E4E7,
        ring = 0x18181B,
        destructive = 0xB91C1C,
        bubbleOutgoing = 0x18181B,
        bubbleOutgoingForeground = 0xFAFAFA,
        bubbleOutgoingMuted = 0xD4D4D8,
        bubbleIncoming = 0xF4F4F5,
        selectionFill = 0x18181B,
        selectionForeground = 0xFAFAFA,
        draftForeground = 0x18181B,
        link = LINK_ON_LIGHT,
    )

    fun forMode(mode: ThemeMode): PostboxPalette = when (mode) {
        ThemeMode.ZincDark -> ZincDark
        ThemeMode.Amoled -> Amoled
        ThemeMode.Light -> Light
    }
}

object Wcag {
    fun relativeLuminance(rgb: Int): Double {
        val r = linearChannel((rgb shr 16) and 0xFF)
        val g = linearChannel((rgb shr 8) and 0xFF)
        val b = linearChannel(rgb and 0xFF)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    fun contrastRatio(a: Int, b: Int): Double {
        val la = relativeLuminance(a)
        val lb = relativeLuminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    fun blendRgb(fg: Int, bg: Int, weight: Int): Int {
        val inverse = 255 - weight
        fun channel(shift: Int): Int =
            (((fg shr shift) and 0xFF) * weight + ((bg shr shift) and 0xFF) * inverse) / 255
        return (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }

    fun archivedRowColor(fg: Int, bg: Int): Int = blendRgb(fg, bg, ARCHIVED_ROW_FOREGROUND_WEIGHT)

    fun archivedTextColor(fg: Int, bg: Int): Int {
        val blended = archivedRowColor(fg, bg)
        return if (contrastRatio(blended, bg) >= WCAG_AA) blended else fg
    }

    private fun linearChannel(channel: Int): Double {
        val v = channel / 255.0
        return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    }
}

object ProviderBadges {
    fun glyph(provider: ProviderKind): String = when (provider) {
        ProviderKind.WhatsApp -> "W"
        ProviderKind.Slack -> "S"
        ProviderKind.Telegram -> "TG"
        ProviderKind.Signal -> "SG"
        ProviderKind.Sms -> "SM"
    }

    fun railBadge(provider: ProviderKind): String = when (provider) {
        ProviderKind.WhatsApp -> "WA"
        ProviderKind.Slack -> "SL"
        ProviderKind.Telegram -> "TG"
        ProviderKind.Signal -> "SG"
        ProviderKind.Sms -> "SM"
    }

    fun color(provider: ProviderKind): Int = when (provider) {
        ProviderKind.WhatsApp -> 0x16A34A
        ProviderKind.Slack -> 0x4A154B
        ProviderKind.Telegram -> 0x2AABEE
        ProviderKind.Signal -> 0x3A76F0
        ProviderKind.Sms -> 0x0F766E
    }

    fun foreground(provider: ProviderKind): Int {
        val brand = color(provider)
        val white = 0xFFFFFF
        val black = 0x000000
        return if (Wcag.contrastRatio(white, brand) >= Wcag.contrastRatio(black, brand)) white else black
    }
}

fun rgb(value: Int): Color = Color(0xFF000000.toInt() or value)

fun PostboxPalette.colorScheme(dark: Boolean): ColorScheme = if (dark) {
    darkColorScheme(
        primary = rgb(primary),
        onPrimary = rgb(primaryForeground),
        secondary = rgb(secondary),
        onSecondary = rgb(foreground),
        background = rgb(background),
        onBackground = rgb(foreground),
        surface = rgb(background),
        onSurface = rgb(foreground),
        surfaceVariant = rgb(muted),
        onSurfaceVariant = rgb(mutedForeground),
        surfaceContainer = rgb(card),
        surfaceContainerLow = rgb(sidebar),
        surfaceContainerHigh = rgb(popover),
        outline = rgb(border),
        outlineVariant = rgb(border),
        error = rgb(destructive),
        onError = rgb(background),
        secondaryContainer = rgb(accent),
        onSecondaryContainer = rgb(foreground),
    )
} else {
    lightColorScheme(
        primary = rgb(primary),
        onPrimary = rgb(primaryForeground),
        secondary = rgb(secondary),
        onSecondary = rgb(foreground),
        background = rgb(background),
        onBackground = rgb(foreground),
        surface = rgb(background),
        onSurface = rgb(foreground),
        surfaceVariant = rgb(muted),
        onSurfaceVariant = rgb(mutedForeground),
        surfaceContainer = rgb(sidebar),
        surfaceContainerLow = rgb(sidebar),
        surfaceContainerHigh = rgb(popover),
        outline = rgb(border),
        outlineVariant = rgb(border),
        error = rgb(destructive),
        onError = rgb(background),
        secondaryContainer = rgb(accent),
        onSecondaryContainer = rgb(foreground),
    )
}

val LocalPostboxPalette = staticCompositionLocalOf { PostboxPalettes.ZincDark }

@Composable
fun PostboxTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val palette = PostboxPalettes.forMode(mode)
    CompositionLocalProvider(LocalPostboxPalette provides palette) {
        MaterialTheme(colorScheme = palette.colorScheme(dark = mode != ThemeMode.Light), content = content)
    }
}
