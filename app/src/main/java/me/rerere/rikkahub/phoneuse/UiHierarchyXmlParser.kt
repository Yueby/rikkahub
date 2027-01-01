package me.rerere.rikkahub.phoneuse

import org.w3c.dom.Element
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.SAXParseException
import org.xml.sax.helpers.DefaultHandler
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory

private const val MAX_ELEMENTS = 150
private const val MAX_LABEL_CHARS = 80
private const val MAX_LABEL_PARTS = 3
private const val MAX_DEPTH = 128
private val BOUNDS = Regex("""\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]""")

internal object UiHierarchyXmlParser {
    fun parse(xml: String, ownPackageName: String, width: Int, height: Int): PhoneScreen {
        val elements = mutableListOf<PhoneElement>()
        val packages = linkedSetOf<String>()
        var truncated = false

        fun collectLabels(parent: Element, depth: Int, labels: MutableList<String>) {
            if (depth >= MAX_DEPTH) return
            for (child in parent.children()) {
                if (labels.size >= MAX_LABEL_PARTS) return
                if (child.getAttribute("package") == ownPackageName || child.flag("clickable")) continue
                child.label().takeIf { it.isNotEmpty() }?.let(labels::add)
                collectLabels(child, depth + 1, labels)
            }
        }

        fun visit(node: Element, absorbed: Boolean, depth: Int) {
            if (depth >= MAX_DEPTH) {
                truncated = true
                return
            }
            val packageName = node.getAttribute("package")
            if (packageName == ownPackageName) return
            if (packageName.isNotBlank()) packages += packageName

            val className = node.getAttribute("class").substringAfterLast('.').ifBlank { "View" }
            val clickable = node.flag("clickable")
            val editable = className.contains("EditText") || className.contains("AutoCompleteTextView") ||
                (node.flag("focusable") && clickable && className == "View" && node.flag("focused"))
            val scrollable = node.flag("scrollable")
            val checkable = node.flag("checkable")
            val interactive = clickable || editable || scrollable || checkable || node.flag("long-clickable")
            var label = node.label()
            if (label.isEmpty() && clickable) {
                label = buildList { collectLabels(node, depth, this) }.joinToString(" ")
            }
            val mergedLabels = label.isNotEmpty() && node.label().isEmpty()

            if (interactive || (label.isNotEmpty() && !absorbed)) {
                val bounds = node.bounds(width, height)
                if (bounds != null) {
                    if (elements.size < MAX_ELEMENTS) {
                        elements += PhoneElement(
                            index = elements.size,
                            className = className,
                            label = label.replace('\n', ' ').trim().let {
                                if (it.length > MAX_LABEL_CHARS) it.take(MAX_LABEL_CHARS) + "…" else it
                            },
                            resourceId = node.getAttribute(
                                "resource-id"
                            ).substringAfterLast('/').takeIf { it.isNotBlank() },
                            left = bounds.left,
                            top = bounds.top,
                            right = bounds.right,
                            bottom = bounds.bottom,
                            clickable = clickable,
                            editable = editable,
                            scrollable = scrollable,
                            checked = if (checkable) node.flag("checked") else null,
                            focused = editable && node.flag("focused"),
                        )
                    } else {
                        truncated = true
                    }
                }
            }
            node.children().forEach { visit(it, absorbed || mergedLabels, depth + 1) }
        }

        readHierarchy(xml)?.children()?.forEach { visit(it, absorbed = false, depth = 0) }
        return PhoneScreen(
            packageName = packages.firstOrNull(),
            appLabel = null,
            packages = packages,
            width = width,
            height = height,
            keyboardVisible = false,
            elements = elements,
            truncated = truncated,
        )
    }

    private fun readHierarchy(xml: String): Element? {
        if (xml.contains("<!DOCTYPE")) return null
        val builder = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        builder.setEntityResolver { _, _ -> throw SAXException("External entities are disabled.") }
        builder.setErrorHandler(object : DefaultHandler() {
            override fun error(e: SAXParseException) = throw e
            override fun fatalError(e: SAXParseException) = throw e
        })
        return try {
            builder.parse(InputSource(StringReader(xml))).documentElement.takeIf { it.tagName == "hierarchy" }
        } catch (_: SAXException) {
            null
        }
    }

    private fun Element.children(): Sequence<Element> = sequence {
        var child = firstChild
        while (child != null) {
            if (child is Element && child.tagName == "node") yield(child)
            child = child.nextSibling
        }
    }

    private fun Element.flag(name: String) = getAttribute(name) == "true"

    private fun Element.label(): String {
        if (flag("password")) return ""
        return getAttribute("text").ifBlank { getAttribute("content-desc") }.ifBlank { getAttribute("hint") }
    }

    private fun Element.bounds(width: Int, height: Int): Bounds? {
        val match = BOUNDS.matchEntire(getAttribute("bounds")) ?: return null
        val left = match.groupValues[1].toIntOrNull()?.coerceAtLeast(0) ?: return null
        val top = match.groupValues[2].toIntOrNull()?.coerceAtLeast(0) ?: return null
        val right = match.groupValues[3].toIntOrNull()?.coerceAtMost(width) ?: return null
        val bottom = match.groupValues[4].toIntOrNull()?.coerceAtMost(height) ?: return null
        return Bounds(left, top, right, bottom).takeIf { left < right && top < bottom }
    }

    private data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int)
}
