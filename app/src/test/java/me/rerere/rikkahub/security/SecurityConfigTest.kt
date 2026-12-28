package me.rerere.rikkahub.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class SecurityConfigTest {

    @Test
    fun `manifest disables auto backup and cleartext traffic and references security configs`() {
        val doc = parseXml(File(locateAppMainDir(), "AndroidManifest.xml"))
        val applications = doc.getElementsByTagName("application")
        assertEquals(1, applications.length)
        val application = applications.item(0) as Element

        assertEquals(
            "false",
            application.getAttributeNS(ANDROID_NS, "allowBackup"),
        )
        assertEquals(
            "false",
            application.getAttributeNS(ANDROID_NS, "usesCleartextTraffic"),
        )
        assertEquals(
            "@xml/network_security_config",
            application.getAttributeNS(ANDROID_NS, "networkSecurityConfig"),
        )
        assertEquals(
            "@xml/data_extraction_rules",
            application.getAttributeNS(ANDROID_NS, "dataExtractionRules"),
        )
        assertEquals(
            "@xml/backup_rules",
            application.getAttributeNS(ANDROID_NS, "fullBackupContent"),
        )
    }

    @Test
    fun `network security config disables global cleartext and user CA trust`() {
        val doc = parseXml(File(locateAppMainDir(), "res/xml/network_security_config.xml"))

        val baseConfigs = doc.childElements("base-config")
        assertEquals(1, baseConfigs.size)
        val baseConfig = baseConfigs.single()
        assertEquals("false", baseConfig.getAttribute("cleartextTrafficPermitted"))

        val baseCertSources = baseConfig.descendantElements("certificates")
            .map { it.getAttribute("src") }
        assertTrue("base-config should trust system CAs", baseCertSources.contains("system"))
        assertFalse("base-config must not trust user CAs", baseCertSources.contains("user"))

        val allCertSources = doc.documentElement.descendantElements("certificates")
            .map { it.getAttribute("src") }
        assertFalse("network_security_config must not trust user CAs", allCertSources.contains("user"))
    }

    @Test
    fun `network security config only permits cleartext traffic for loopback domains`() {
        val doc = parseXml(File(locateAppMainDir(), "res/xml/network_security_config.xml"))

        val domainConfigs = doc.childElements("domain-config")
        assertEquals(1, domainConfigs.size)
        val loopbackConfig = domainConfigs.single()
        assertEquals("true", loopbackConfig.getAttribute("cleartextTrafficPermitted"))

        val domains = loopbackConfig.descendantElements("domain")
            .map { it.textContent.trim() }
            .toSet()
        assertEquals(setOf("localhost", "127.0.0.1"), domains)
    }

    @Test
    fun `data extraction rules exclude all sensitive domains from cloud backup and device transfer`() {
        val doc = parseXml(File(locateAppMainDir(), "res/xml/data_extraction_rules.xml"))

        for (sectionName in listOf("cloud-backup", "device-transfer")) {
            val sections = doc.childElements(sectionName)
            assertEquals("Expected single <$sectionName> element", 1, sections.size)
            val section = sections.single()

            val includes = section.descendantElements("include")
            assertTrue("<$sectionName> must not include any domain", includes.isEmpty())

            val excludedByDomain = section.descendantElements("exclude")
                .associate { it.getAttribute("domain") to it.getAttribute("path") }

            for (domain in REQUIRED_EXCLUDED_DOMAINS) {
                assertNotNull("<$sectionName> must exclude domain '$domain'", excludedByDomain[domain])
                assertEquals(
                    "<$sectionName> should exclude entire '$domain' domain",
                    ".",
                    excludedByDomain[domain],
                )
            }
        }
    }

    @Test
    fun `legacy backup rules exclude all sensitive domains`() {
        val doc = parseXml(File(locateAppMainDir(), "res/xml/backup_rules.xml"))
        val root = doc.documentElement
        assertEquals("full-backup-content", root.tagName)

        val includes = root.descendantElements("include")
        assertTrue("backup_rules.xml must not include any domain", includes.isEmpty())

        val excludedByDomain = root.descendantElements("exclude")
            .associate { it.getAttribute("domain") to it.getAttribute("path") }

        for (domain in REQUIRED_EXCLUDED_DOMAINS) {
            assertNotNull("backup_rules.xml must exclude domain '$domain'", excludedByDomain[domain])
            assertEquals(
                "backup_rules.xml should exclude entire '$domain' domain",
                ".",
                excludedByDomain[domain],
            )
        }
    }

    private fun locateAppMainDir(): File {
        val candidates = listOf(
            File("src/main"),
            File("app/src/main"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Unable to locate app/src/main from working directory ${File(".").absolutePath}")
    }

    private fun parseXml(file: File): Document {
        assertTrue("Expected file to exist: ${file.absolutePath}", file.isFile)
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
        }
        return factory.newDocumentBuilder().parse(file)
    }

    private fun Document.childElements(tagName: String): List<Element> =
        documentElement.descendantElements(tagName)

    private fun Element.descendantElements(tagName: String): List<Element> {
        val nodes = getElementsByTagName(tagName)
        return buildList(nodes.length) {
            for (i in 0 until nodes.length) {
                val node = nodes.item(i)
                if (node is Element) {
                    add(node)
                }
            }
        }
    }

    companion object {
        private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
        private val REQUIRED_EXCLUDED_DOMAINS = listOf(
            "root",
            "file",
            "database",
            "sharedpref",
            "external",
        )
    }
}
