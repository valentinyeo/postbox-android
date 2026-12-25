package dev.postbox.android

import dev.postbox.android.data.ProviderKind
import dev.postbox.android.data.ThemeMode
import dev.postbox.android.ui.theme.ARCHIVE_SWIPE
import dev.postbox.android.ui.theme.ARCHIVE_SWIPE_FOREGROUND
import dev.postbox.android.ui.theme.LINK_ON_DARK
import dev.postbox.android.ui.theme.LINK_ON_LIGHT
import dev.postbox.android.ui.theme.PostboxPalettes
import dev.postbox.android.ui.theme.ProviderBadges
import dev.postbox.android.ui.theme.WCAG_AA
import dev.postbox.android.ui.theme.Wcag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PostboxThemeContrastTest {
    @Test
    fun wcagReferenceValuesMatchPostboxRs() {
        assertEquals(21.0, Wcag.contrastRatio(0x000000, 0xFFFFFF), 1e-6)
        assertEquals(1.0, Wcag.contrastRatio(0x252B28, 0x252B28), 1e-6)
        assertEquals(4.478089, Wcag.contrastRatio(0x777777, 0xFFFFFF), 1e-5)
        assertEquals(Wcag.contrastRatio(0x123456, 0xABCDEF), Wcag.contrastRatio(0xABCDEF, 0x123456), 1e-12)
    }

    @Test
    fun allThreeThemesMeetWcagAaContrast() {
        val failures = mutableListOf<String>()
        for (mode in ThemeMode.entries) {
            val p = PostboxPalettes.forMode(mode)
            for ((surfaceName, surface) in p.surfaces) {
                for ((textName, text) in p.texts) {
                    val ratio = Wcag.contrastRatio(text, surface)
                    if (ratio < WCAG_AA) failures += "$mode $textName on $surfaceName = ${"%.2f".format(ratio)}"
                }
            }
            val pairs = listOf(
                "primary_foreground on primary" to Wcag.contrastRatio(p.primaryForeground, p.primary),
                "selection" to Wcag.contrastRatio(p.selectionForeground, p.selectionFill),
                "outgoing bubble" to Wcag.contrastRatio(p.bubbleOutgoingForeground, p.bubbleOutgoing),
                "outgoing muted" to Wcag.contrastRatio(p.bubbleOutgoingMuted, p.bubbleOutgoing),
                "archived row sidebar" to Wcag.contrastRatio(Wcag.archivedRowColor(p.foreground, p.sidebar), p.sidebar),
                "archived row accent" to Wcag.contrastRatio(Wcag.archivedRowColor(p.foreground, p.accent), p.accent),
                "archived muted text" to Wcag.contrastRatio(Wcag.archivedTextColor(p.mutedForeground, p.sidebar), p.sidebar),
                "draft on sidebar" to Wcag.contrastRatio(p.draftColor(p.sidebar), p.sidebar),
                "draft on accent" to Wcag.contrastRatio(p.draftColor(p.accent), p.accent),
            )
            for ((name, ratio) in pairs) {
                if (ratio < WCAG_AA) failures += "$mode $name = ${"%.2f".format(ratio)}"
            }
            for (bg in listOf(p.bubbleIncoming, p.bubbleOutgoing, p.card, p.popover, p.accent, p.background)) {
                val ratio = Wcag.contrastRatio(p.linkColor(bg), bg)
                if (ratio < WCAG_AA) failures += "$mode link on ${Integer.toHexString(bg)} = ${"%.2f".format(ratio)}"
            }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun archiveSwipeLabelMeetsWcagAa() {
        assertTrue(Wcag.contrastRatio(ARCHIVE_SWIPE_FOREGROUND, ARCHIVE_SWIPE) >= WCAG_AA)
    }

    @Test
    fun palettesMatchPostboxRsTokens() {
        assertEquals(0x09090B, PostboxPalettes.ZincDark.background)
        assertEquals(0xA1A1AA, PostboxPalettes.ZincDark.mutedForeground)
        assertEquals(0x000000, PostboxPalettes.Amoled.background)
        assertEquals(0x222226, PostboxPalettes.Amoled.border)
        assertEquals(0xFFFFFF, PostboxPalettes.Light.background)
        assertEquals(0xB91C1C, PostboxPalettes.Light.destructive)
        assertEquals(LINK_ON_DARK, PostboxPalettes.ZincDark.link)
        assertEquals(LINK_ON_DARK, PostboxPalettes.Amoled.link)
        assertEquals(LINK_ON_LIGHT, PostboxPalettes.Light.link)
        assertEquals(LINK_ON_DARK, PostboxPalettes.Light.linkColor(PostboxPalettes.Light.bubbleOutgoing))
    }

    @Test
    fun archivedRowColorMatchesThe180Over255Blend() {
        val zinc = PostboxPalettes.ZincDark
        val amoled = PostboxPalettes.Amoled
        val light = PostboxPalettes.Light
        assertEquals(0xB4B4B4, Wcag.archivedRowColor(zinc.foreground, zinc.sidebar))
        assertEquals(0xB1B1B2, Wcag.archivedRowColor(amoled.foreground, amoled.sidebar))
        assertEquals(0x4F4F51, Wcag.archivedRowColor(light.foreground, light.sidebar))
    }

    @Test
    fun providerBadgesUsePostboxRsBrandColorsAndGlyphs() {
        assertEquals(0x16A34A, ProviderBadges.color(ProviderKind.WhatsApp))
        assertEquals(0x4A154B, ProviderBadges.color(ProviderKind.Slack))
        assertEquals(0x2AABEE, ProviderBadges.color(ProviderKind.Telegram))
        assertEquals(0x3A76F0, ProviderBadges.color(ProviderKind.Signal))
        assertEquals(0x0F766E, ProviderBadges.color(ProviderKind.Sms))
        assertEquals("W", ProviderBadges.glyph(ProviderKind.WhatsApp))
        assertEquals("S", ProviderBadges.glyph(ProviderKind.Slack))
        assertEquals("TG", ProviderBadges.glyph(ProviderKind.Telegram))
        assertEquals("SG", ProviderBadges.glyph(ProviderKind.Signal))
        assertEquals("WA", ProviderBadges.railBadge(ProviderKind.WhatsApp))
        for (provider in ProviderKind.entries) {
            val ratio = Wcag.contrastRatio(ProviderBadges.foreground(provider), ProviderBadges.color(provider))
            assertTrue("$provider badge glyph contrast $ratio", ratio >= 3.0)
        }
    }
}
