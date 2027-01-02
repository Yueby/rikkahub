package me.rerere.rikkahub.enhancement.extensions

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import java.security.MessageDigest
import java.util.Collections

internal fun projectDigest(
    manifest: ExtensionManifest,
    source: String,
    files: Map<String, String>,
    directories: Set<String>,
    locks: Map<String, LockedLibrary> = emptyMap(),
): String {
    val normalized = manifest.copy(
        capabilities = manifest.capabilities.sortedBy { it.name }.toSet(),
        permissions = manifest.permissions.copy(
            allowedDomains = manifest.permissions.allowedDomains.sorted(),
            allowedImageDomains = manifest.permissions.allowedImageDomains.sorted(),
        ),
    )
    val digest = MessageDigest.getInstance("SHA-256")
    fun field(value: String) {
        val bytes = value.encodeToByteArray(throwOnInvalidSequence = true)
        digest.update("${bytes.size}:".encodeToByteArray())
        digest.update(bytes)
    }
    field(Json.encodeToJsonElement(normalized).canonical().toString())
    field(source)
    files.toSortedMap().forEach { (path, text) ->
        field("file:$path")
        field(text)
    }
    directories.sorted().forEach { field("dir:$it") }
    locks.toSortedMap().forEach { (id, lock) ->
        field("lib:$id")
        field(lock.digest)
    }
    return digest.digest().toHexString()
}

private fun JsonElement.canonical(depth: Int = 0, sort: Boolean = true): JsonElement {
    require(depth <= 64) { "Manifest nested too deeply" }
    return when (this) {
        is JsonObject -> {
            val fields = if (sort) toSortedMap() else this
            JsonObject(Collections.unmodifiableMap(fields.mapValues { it.value.canonical(depth + 1, sort) }))
        }
        is JsonArray -> JsonArray(Collections.unmodifiableList(map { it.canonical(depth + 1, sort) }))
        else -> this
    }
}

private fun <K, V> Map<K, V>.frozen() = Collections.unmodifiableMap(toMap())
private fun <T> Set<T>.frozen() = Collections.unmodifiableSet(toSet())

private fun ExtensionManifest.frozen() = copy(
    capabilities = capabilities.frozen(),
    permissions = permissions.copy(
        allowedDomains = Collections.unmodifiableList(permissions.allowedDomains.toList()),
        allowedImageDomains = Collections.unmodifiableList(permissions.allowedImageDomains.toList()),
    ),
    tools = Collections.unmodifiableList(tools.map {
        it.copy(
            parameters = it.parameters.canonical(sort = false) as JsonObject,
            required = Collections.unmodifiableList(it.required.toList()),
        )
    }),
    commands = Collections.unmodifiableList(commands.toList()),
    dependencies = dependencies.frozen(),
)

internal fun InstalledExtension.frozen() = copy(
    manifest = manifest.frozen(),
    files = files.frozen(),
    directories = directories.frozen(),
    lockedLibraries = lockedLibraries.mapValues { (_, lock) ->
        lock.copy(
            manifest = lock.manifest.frozen(),
            files = lock.files.frozen(),
            directories = lock.directories.frozen()
        )
    }.frozen(),
)

internal fun projectDirectories(files: Set<String>, explicit: Set<String>): Set<String> = buildSet {
    addAll(explicit)
    for (path in files + explicit) {
        var slash = path.indexOf('/')
        while (slash >= 0) {
            add(path.substring(0, slash))
            slash = path.indexOf('/', slash + 1)
        }
    }
}

internal fun validateProjectPath(path: String) {
    require(path.length <= MAX_PROJECT_PATH_LENGTH && path.substringBefore('/').lowercase() !in
        setOf("manifest.json", "package.json", ".rikka", "@lib")) { "Invalid or reserved project path: $path" }
    require('\\' !in path && ':' !in path && path.none(Char::isISOControl))
    require(path.split('/').none { it.isBlank() || it == "." || it == ".." }) { "Invalid project path: $path" }
    require(path.encodeToByteArray(throwOnInvalidSequence = true).size <= MAX_PROJECT_PATH_LENGTH)
}

internal fun validateProject(project: InstalledExtension) {
    fun validateTree(manifest: ExtensionManifest, source: String, files: Map<String, String>, dirs: Set<String>) {
        validateManifest(manifest)
        require(files.size + dirs.size + 2 <= MAX_ENTRIES)
        require(source.isNotBlank()) { "Extension entry is empty" }
        require(manifest.entry !in files) { "Duplicate extension entry" }
        val paths = files.keys + manifest.entry
        (paths + dirs).forEach(::validateProjectPath)
        val allDirs = projectDirectories(paths, dirs)
        require(paths.none { it in allDirs }) { "File and directory paths conflict" }
    }
    with(project) {
        validateTree(manifest, scriptSource, files, directories)
        require(manifest.dependencies == lockedLibraries.mapValues { it.value.version }) { "Invalid dependency locks" }
        require(lockedLibraries.size <= MAX_ENTRIES)
        for ((id, lock) in lockedLibraries) {
            require(id == lock.id && id != manifest.id && lock.manifest.kind == ExtensionKind.LIBRARY)
            validateTree(lock.manifest, lock.source, lock.files, lock.directories)
            require(lock.digest == projectDigest(lock.manifest, lock.source, lock.files, lock.directories)) {
                "Library digest mismatch: $id"
            }
        }
        val entries = archiveEntries()
        require(entries.size <= MAX_ENTRIES) { "项目最多包含 $MAX_ENTRIES 个条目（含清单、目录和依赖）" }
        var total = 0
        for ((path, text) in entries) {
            val size = text.encodeToByteArray(throwOnInvalidSequence = true).size
            // Legacy single-file packages could have a larger manifest than ZIP allows.
            require(size <= MAX_ENTRY_BYTES || (!requiresZip && path == "manifest.json")) { "File too large: $path" }
            total += size
            require(total <= MAX_TOTAL_BYTES) { "Extension project too large" }
        }
    }
}

/** A private draft per transaction. Paths refer to the current state of this batch. */
class ExtensionProjectEditor internal constructor(
    private val initial: InstalledExtension,
    private val libraries: List<InstalledExtension>,
) {
    var manifest = initial.manifest
    private val files = initial.files.toMutableMap().apply { put(initial.manifest.entry, initial.scriptSource) }
    private val directories = initial.directories.toMutableSet()
    private val locks = initial.lockedLibraries.toMutableMap()
    private val allDirectories get() = projectDirectories(files.keys, directories)

    fun readFile(path: String): String? = files[path]
    internal fun lockedLibrary(id: String): LockedLibrary? = locks[id]

    internal fun pathsAt(path: String): List<ExtensionProjectPath> =
        (files.keys.map { ExtensionProjectPath(it, false) } + allDirectories.map { ExtensionProjectPath(it, true) })
            .filter { it.path == path || it.path.startsWith("$path/") }.sortedBy { it.path }

    private fun requireVacant(path: String) {
        validateProjectPath(path)
        require(path !in files && path !in allDirectories) { "Project path already exists: $path" }
        require(files.keys.none { path.startsWith("$it/") }) { "Parent is a file: $path" }
    }

    fun createFile(path: String, content: String = "") {
        requireVacant(path)
        files[path] = content
    }

    fun writeFile(path: String, content: String) {
        require(path in files) { "Missing project file: $path" }
        files[path] = content
    }

    fun createDirectory(path: String) {
        requireVacant(path)
        directories.add(path)
    }

    fun setEntry(path: String) {
        require(path in files) { "Missing entry: $path" }
        manifest = manifest.copy(entry = path)
    }

    fun move(from: String, to: String) {
        requireVacant(to)
        require(!to.startsWith("$from/")) { "Cannot move into a descendant" }
        require(from in files || from in allDirectories) { "Missing project path: $from" }
        fun moved(path: String) = if (path == from || path.startsWith("$from/")) to + path.removePrefix(from) else path
        for (path in files.keys.toList()) {
            val target = moved(path)
            if (path != target) files[target] = files.remove(path)!!
        }
        for (path in directories.toList()) {
            val target = moved(path)
            if (path != target) {
                directories.remove(path)
                directories.add(target)
            }
        }
        manifest = manifest.copy(entry = moved(manifest.entry))
        keepEmptyParent(from)
    }

    fun delete(path: String) {
        require(path in files || path in allDirectories) { "Missing project path: $path" }
        files.keys.removeAll { it == path || it.startsWith("$path/") }
        directories.removeAll { it == path || it.startsWith("$path/") }
        keepEmptyParent(path)
    }

    private fun keepEmptyParent(path: String) {
        val parent = path.substringBeforeLast('/', "")
        if (parent.isNotEmpty() && parent !in allDirectories) directories.add(parent)
    }

    /** Pass the exact digest reviewed by the user for both initial pinning and upgrades. */
    fun lockLibrary(id: String, expectedDigest: String) {
        val library = requireNotNull(libraries.find { it.manifest.id == id }) { "Missing library: $id" }
        require(library.manifest.kind == ExtensionKind.LIBRARY && library.contentDigest == expectedDigest) {
            "Library changed, review again: $id"
        }
        locks[id] =
            LockedLibrary(library.manifest, library.scriptSource, expectedDigest, library.files, library.directories)
        manifest = manifest.copy(dependencies = manifest.dependencies + (id to library.manifest.version))
    }

    fun removeLibrary(id: String) {
        require(locks.remove(id) != null) { "Unknown dependency: $id" }
        manifest = manifest.copy(dependencies = manifest.dependencies - id)
    }

    internal fun finish(): InstalledExtension {
        require(manifest.id == initial.manifest.id && manifest.kind == initial.manifest.kind)
        return initial.copy(
            manifest = manifest,
            scriptSource = requireNotNull(files[manifest.entry]) { "Missing entry: ${manifest.entry}" },
            files = files - manifest.entry,
            directories = directories.toSet(),
            lockedLibraries = locks.toMap(),
        ).frozen()
    }
}
