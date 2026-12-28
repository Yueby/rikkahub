package me.rerere.rikkahub.enhancement.extensions

import com.dokar.quickjs.ModuleContent
import com.dokar.quickjs.ModuleImportType
import com.dokar.quickjs.moduleLoader

internal const val EXTENSION_RUNNER = ":runner"
internal const val PROJECT_ROOT = ":project/"

/** Canonical module names never leave this VM. A library gets a separate root, even for dynamic imports. */
internal fun InstalledExtension.moduleLoaderForProject() = moduleLoader {
    normalize { base, specifier ->
        normalizeImport(base, specifier) ?: ":denied"
    }
    load { name, type ->
        val content = when {
            name.startsWith("@lib/") -> {
                val path = name.removePrefix("@lib/")
                lockedLibraries[path.substringBefore('/')]?.readFile(path.substringAfter('/'))
            }
            name.startsWith(PROJECT_ROOT) -> readFile(name.removePrefix(PROJECT_ROOT))
            else -> null
        }
        if (content == null || manifest.moduleMode != ExtensionModuleMode.ESM) return@load null
        val extension = name.substringAfterLast('.').lowercase()
        when (type) {
            ModuleImportType.Js -> if (extension == "js" || extension == "mjs") ModuleContent.Source(content) else null
            ModuleImportType.Json -> if (extension == "json") ModuleContent.Json(content) else null
            ModuleImportType.Text -> ModuleContent.Text(content)
            ModuleImportType.Bytes -> null
        }
    }
}

private fun InstalledExtension.normalizeImport(base: String, specifier: String): String? {
    if (manifest.moduleMode != ExtensionModuleMode.ESM || specifier.length > MAX_PROJECT_PATH_LENGTH * 2) return null
    if (base == EXTENSION_RUNNER) return if (specifier == "./${manifest.entry}") PROJECT_ROOT + manifest.entry else null
    val path: String
    val prefix: String
    if (base.startsWith("@lib/")) {
        val library = lockedLibraries[base.removePrefix("@lib/").substringBefore('/')] ?: return null
        prefix = "@lib/${library.id}/"
        path = base.removePrefix(prefix)
        if (library.readFile(path) == null) return null
    } else {
        if (!base.startsWith(PROJECT_ROOT)) return null
        prefix = PROJECT_ROOT
        path = base.removePrefix(prefix)
        if (readFile(path) == null) return null
        if (specifier.startsWith("@lib/")) {
            val library = lockedLibraries[specifier.removePrefix("@lib/")] ?: return null
            return "$specifier/${library.manifest.entry}"
        }
    }
    if (!specifier.startsWith("./") && !specifier.startsWith("../")) return null
    val parts = path.split('/').dropLast(1).toMutableList()
    for (part in specifier.split('/')) {
        when (part) {
            "" -> return null
            "." -> continue
            ".." -> if (parts.isEmpty()) return null else parts.removeAt(parts.lastIndex)
            else -> parts.add(part)
        }
    }
    if (parts.isEmpty() || parts.first() == "@lib") return null
    return prefix + parts.joinToString("/")
}
