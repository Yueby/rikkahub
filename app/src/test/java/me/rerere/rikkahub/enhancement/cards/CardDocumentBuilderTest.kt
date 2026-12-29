package me.rerere.rikkahub.enhancement.cards

import com.dokar.quickjs.quickJs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import me.rerere.rikkahub.data.datastore.DisplaySetting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CardDocumentBuilderTest {
    private val theme = CardTheme(true, mapOf("--md-surface" to "#111111"))

    @Test
    fun proxyCompatibilityRequiresBothSwitchesAndAnEmbeddedImage() {
        val mode = AssistantHtmlCardMode.FOLLOW_GLOBAL
        val settings = DisplaySetting(allowHtmlCardExternalResources = true)
        assertFalse(settings.resolveHtmlCards(mode).allowFakeIp)
        val optedIn = settings.copy(allowHtmlCardFakeIp = true)
        assertFalse(optedIn.copy(allowHtmlCardExternalResources = false).resolveHtmlCards(mode).allowFakeIp)
        val url = "https://images.example.org/avatar?a=1&b=2"
        val config = optedIn.resolveHtmlCards(mode)
        val photo = config.forCard("""<img src="https://images.example.org/avatar?a=1&amp;b=2">""")
        assertTrue(photo.allowFakeIp)
        assertEquals(setOf(url), photo.allowedImageUrls)
        assertFalse(config.forCard("""<a href="$url">link</a>""").allowFakeIp)
        val restricted = config.copy(allowExternalResources = false, allowedImageUrls = setOf(url))
        assertFalse(restricted.forCard("<div>local</div>").hasNetworkAccess)
        assertFalse(restricted.forCard("""<img src="https://other.example.org/x">""").hasNetworkAccess)
        assertEquals(
            setOf(url),
            restricted.forCard("""<img srcset="$url 1x, https://other.example.org/x 2x">""").allowedImageUrls
        )
    }

    @Test
    fun dropsLeadingXmlDeclarationAndStylesTopLevelSvg() {
        val svg = "<svg viewBox='0 0 10 10'><circle r='5'/></svg>"
        val result = CardDocumentBuilder.build(" \n\uFEFF\t<?XML version='1.0'?>\n$svg", theme, false)

        assertTrue(result.startsWith("<!DOCTYPE html>"))
        assertFalse(result.contains("<?xml", ignoreCase = true))
        assertTrue(result.contains(svg))
        assertTrue(
            result.contains(":where(body > svg[viewBox]){display:block;max-width:100%;height:auto;margin:0 auto}")
        )
        assertTrue(result.contains(":where(body > svg:not([viewBox])){display:block;margin:0 auto}"))
    }

    @Test
    fun readsLiveMediaMatchesAndUpdatesRetentionWithSubscriptions() = runTest {
        val html = CardDocumentBuilder.build("<div>Card</div>", theme, false)
        val runtime = html.substringAfter("<script>").substringBefore("</script>")
        quickJs(Dispatchers.Default) {
            evaluate<Unit>(
                """
                const window = globalThis;
                const document = { documentElement: {
                  dataset: { theme: 'dark' }, classList: { toggle() {} }, style: { setProperty() {} },
                } };
                const addEventListener = () => {};
                let evaluations = 0;
                window.matchMedia = query => {
                  evaluations++;
                  return { matches: query !== 'not all' };
                };
                $runtime
                const query = '(prefers-color-scheme: dark)';
                const readOnly = matchMedia(query);
                for (let i = 0; i < 100; i++) matchMedia(query);
                if (!readOnly.matches) throw new Error('initial dark match');
                evaluations = 0;
                __rikkaApplyTheme('light');
                if (evaluations !== 0 || readOnly.matches) throw new Error('read-only queries must stay live without subscriptions');

                const observed = matchMedia(query);
                const events = [];
                const listener = event => events.push(event.matches);
                observed.addListener(listener);
                observed.onchange = listener;
                __rikkaApplyTheme('dark');
                observed.removeEventListener('change', listener);
                __rikkaApplyTheme('light');
                observed.onchange = null;
                evaluations = 0;
                __rikkaApplyTheme('dark');
                if (evaluations !== 0 || events.join(',') !== 'true,true,false') {
                  throw new Error('only active subscriptions should be retained and notified');
                }
                """.trimIndent(),
            )
        }
    }

    @Test
    fun injectsOnlyEnabledBridgeApisBeforeCardCode() {
        val card = "<script>window.cardReady = true</script>"
        for (interaction in listOf(false, true)) {
            for (compat in listOf(false, true)) {
                val result = CardDocumentBuilder.build(card, theme, false, interaction, compat)
                assertEquals(interaction, result.contains("window.RikkaCard = Object.freeze"))
                assertEquals(interaction && compat, result.contains("window.TavernHelper = Object.freeze"))
                assertEquals(interaction && compat, result.contains("const triggerSlash"))
                if (interaction) {
                    assertTrue(result.indexOf("window.RikkaCard =") < result.indexOf(card))
                    assertTrue(result.contains("pending.delete(id)"))
                    assertTrue(result.contains("10000"))
                }
            }
        }
    }

    @Test
    fun injectsPolicyBeforeUserContentInBothDocumentForms() {
        val arbitraryScript = "<script>window.cardReady = true</script>"
        val head = "<head>$arbitraryScript</head>"
        val document = CardDocumentBuilder.build(
            "<!DOCTYPE html><html lang='en'>$head<body>Hi</body></html>",
            theme,
            false
        )
        val fragment = CardDocumentBuilder.build("<div>Hi</div>", theme, false)
        for (result in listOf(document, fragment)) {
            assertEquals(1, Regex("<html[ >]").findAll(result).count())
            assertEquals(1, Regex("<head>").findAll(result).count())
            assertTrue(result.contains("data-theme=\"dark\""))
            assertTrue(result.contains("--md-surface:#111111"))
            assertTrue(result.contains("connect-src 'none'"))
            assertTrue(result.contains("script-src 'unsafe-inline'"))
            assertTrue(result.contains("ResizeObserver"))
            assertTrue(result.contains("MutationObserver"))
            assertFalse(result.contains("https:"))
        }
        assertTrue(document.indexOf("Content-Security-Policy") < document.indexOf(arbitraryScript))
        assertTrue(CardDocumentBuilder.build("<div>Hi</div>", theme, true).contains("img-src data: blob: https:"))
    }

    @Test
    fun imageOnlyModeKeepsOtherNetworkDestinationsDisabled() {
        val html = CardDocumentBuilder.build("", theme, allowExternalResources = false, allowRemoteImages = true)
        assertTrue(html.contains("img-src data: blob: https:;"))
        assertTrue(html.contains("style-src 'unsafe-inline';"))
        assertTrue(html.contains("font-src data:;"))
        assertTrue(html.contains("script-src 'unsafe-inline';"))
        assertTrue(html.contains("connect-src 'none';"))
    }

    @Test
    fun restrictedImagesRequireTheExactPublicHttpsRequest() {
        val allowed = setOf("https://cdn.example/avatar?id=1&size=2")
        assertTrue(isAllowedCardImage("https://CDN.example:443/avatar?id=1&size=2#face", allowed))
        assertFalse(isAllowedCardImage(allowed.first(), emptySet()))
        listOf(
            "https://cdn.example/avatar",
            "https://cdn.example/avatar?id=1&size=2&extra=1",
            "https://cdn.example/avatar?id=1&size=3",
            "https://cdn.example/avatar?size=2&id=1",
            "https://cdn.example/new?id=1&size=2",
            "https://other.example/avatar?id=1&size=2",
            "http://cdn.example/avatar?id=1&size=2",
        ).forEach { assertFalse(it, isAllowedCardImage(it, allowed)) }
        listOf("http://cdn.example/a", "https://localhost/a", "https://127.0.0.1/a", "https://u@cdn.example/a")
            .forEach { assertFalse(it, isAllowedCardImage(it, setOf(it))) }
    }

    @Test
    fun discardsRootAttributesAndRestrictsMediaToLocalData() {
        val html = """<html lang="en" style="color:red" onload="run()"><head></head><body>Hi</body></html>"""
        val result = CardDocumentBuilder.build(html, theme, allowExternalResources = true)
        assertTrue(result.startsWith("<!DOCTYPE html><html data-theme=\"dark\" class=\"dark\"><head><meta "))
        assertFalse(result.contains("onload="))
        assertFalse(result.contains("style=\"color:red\""))
        assertTrue(result.contains("media-src data: blob:;"))
        assertTrue(result.contains("font-src data: https:"))
    }

    @Test
    fun injectsNativeDarkAndLightThemeSynchronization() {
        val darkDoc = CardDocumentBuilder.build(
            "<div>Dark</div>",
            CardTheme(true, mapOf("--md-on-surface" to "#E6E1E5")),
            false
        )
        assertTrue(darkDoc.contains("data-theme=\"dark\" class=\"dark\""))
        assertTrue(darkDoc.contains("color-scheme:dark;--md-is-dark:1;"))
        assertTrue(darkDoc.contains(":where(body)"))
        assertTrue(darkDoc.contains("prefers-color-scheme"))
        assertTrue(darkDoc.contains("window.RikkaCardTheme = Object.freeze"))
        assertTrue(darkDoc.contains("rikka-theme-change"))

        val lightDoc = CardDocumentBuilder.build(
            "<div>Light</div>",
            CardTheme(false, mapOf("--md-on-surface" to "#1C1B1F")),
            false
        )
        assertTrue(lightDoc.contains("data-theme=\"light\" class=\"light\""))
        assertTrue(lightDoc.contains("color-scheme:light;--md-is-dark:0;"))
    }

    @Test
    fun permitsOnlyPublicHttpsResourceAddresses() {
        listOf("https://example.org/a.css", "https://8.8.8.8/font", "https://[2606:4700::1111]/image")
            .forEach { assertTrue(it, CardDocumentBuilder.isAllowedExternalResourceUrl(it)) }
        listOf(
            "http://example.org", "file:///tmp/image", "content://example.org/x", "https://localhost/",
            "https://127.0.0.2", "https://10.3.4.5", "https://172.31.5.2", "https://192.168.3.4",
            "https://169.254.1.2", "https://[::1]", "https://[fd12::1]", "https://[fe80::1]",
            "https://[::ffff:127.0.0.1]", "https://2130706433", "https://0x7f000001",
            "https://127.1", "https://0177.0.0.1", "https://127.0.0.1.nip.io@127.0.0.1",
        ).forEach { assertFalse(it, CardDocumentBuilder.isAllowedExternalResourceUrl(it)) }
    }
}
