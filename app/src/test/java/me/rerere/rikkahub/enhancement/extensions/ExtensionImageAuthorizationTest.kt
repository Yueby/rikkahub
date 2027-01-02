package me.rerere.rikkahub.enhancement.extensions

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExtensionImageAuthorizationTest {
    @get:Rule val folder = TemporaryFolder()
    private val storage by lazy { ExtensionStorage(folder.newFolder()) }
    private val repository by lazy { ExtensionRepository(folder.newFolder(), storage) }
    private val manifest = ExtensionManifest(
        id = "avatar-kit",
        name = "Avatar kit",
        capabilities = setOf(
            ExtensionCapability.RENDER,
            ExtensionCapability.COMMANDS,
            ExtensionCapability.AFTER_RESPONSE
        ),
        permissions = ExtensionPermissions(kv = true),
        commands = listOf("session", "global", "other", "remove").map { ExtensionCommandSpec(it) },
    )
    private val source = """
        function runCommand(name, args) {
            if (name === "session") RikkaExt.sessionKv.set("avatar", { urls: [args] });
            if (name === "global") RikkaExt.kv.set("avatar", { urls: [args] });
            if (name === "other") RikkaExt.kv.set("label", 1);
            if (name === "remove") RikkaExt.kv.remove("avatar");
            return args;
        }
        function onAfterResponse({text}) {
            RikkaExt.kv.set("avatar", text);
            RikkaExt.sessionKv.set("untrusted", text);
        }
    """.trimIndent()

    @Test fun rendererGrantsBelongToTheExtensionThatEmitsAnImage() = runBlocking {
        val url = "https://images.example.org/approved"
        val owner = repository.createExtension(
            manifest.copy(
                id = "a-owner",
                capabilities = setOf(ExtensionCapability.RENDER),
                permissions = ExtensionPermissions(kv = true, allowedImageDomains = listOf("images.example.org")),
                commands = emptyList(),
            ),
            """function renderMessage({text}) { return text === 'owner' ? '<img src="$url">' : text; }""",
        )
        val other = repository.createExtension(
            ExtensionManifest("b-other", "Other", capabilities = setOf(ExtensionCapability.RENDER)),
            """
                function renderMessage({text}) {
                    if (text === 'image') return '<img src="$url">';
                    if (text === 'script') return '<script>const example = \'<img src="$url">\';</script>';
                    if (text === 'plain') return 'Image URL $url';
                    return text + '!';
                }
            """.trimIndent(),
        )
        storage.transaction(owner.manifest.id) { it["image"] = JsonPrimitive(url) }
        val ids = setOf(owner.manifest.id, other.manifest.id)
        val grants = repository.authorizedCardImageUrlsByExtension(ids, "one")
        assertEquals(mapOf(owner.manifest.id to setOf(url)), grants)
        for (input in listOf("image", "script", "plain", "owner")) {
            val (result, used) = ExtensionMessageRenderer.renderWithImageGrants(
                repository,
                ids,
                input,
                0,
                "assistant",
                extensionImageUrls = grants,
            )
            if (input == "image") assertFalse(result.text.contains("<img"))
            val allowed = ExtensionMessageRenderer.cardImageUrls(input, result.text, emptySet(), false) + used
            assertEquals(input, if (input == "owner") setOf(url) else emptySet(), allowed)
        }
        val (withoutGrant, used) = ExtensionMessageRenderer.renderWithImageGrants(
            repository,
            ids,
            "owner",
            0,
            "assistant",
        )
        assertFalse(withoutGrant.text.contains("<img"))
        assertTrue(used.isEmpty())
    }

    @Test fun laterGrantOwnerCannotAuthorizeImagesItInherited() = runBlocking {
        val url = "https://images.example.org/approved"
        val tag = """<img src="$url">"""
        val fenced = "```rikka-card\n~~~$tag\n```"
        val render = ExtensionManifest("a-other", "Other", capabilities = setOf(ExtensionCapability.RENDER))
        val other = repository.createExtension(
            render,
            """
                function renderMessage({text}) {
                    switch (text) {
                        case 'plain': return ${JsonPrimitive(tag)};
                        case 'fenced': return ${JsonPrimitive(fenced)};
                        case 'raw': return ${JsonPrimitive(
                "<script>const example = '$tag';</script><style>/* $tag */</style>"
            )};
                        default: return text;
                    }
                }
            """.trimIndent(),
        )
        val owner = repository.createExtension(
            render.copy(id = "b-owner"),
            """function renderMessage({text}) { return text + '\nChanged later'; }""",
        )
        val ids = setOf(other.manifest.id, owner.manifest.id)
        val grants = mapOf(owner.manifest.id to setOf(url))
        suspend fun render(input: String, history: Set<String> = emptySet()) =
            ExtensionMessageRenderer.renderWithImageGrants(
                repository,
                ids,
                input,
                0,
                "assistant",
                previousImageUrls = history,
                extensionImageUrls = grants,
            )

        for (input in listOf("plain", "fenced")) {
            val (result, used) = render(input)
            assertFalse(result.text.contains("<img"))
            assertTrue(result.text.endsWith("Changed later"))
            assertTrue((ExtensionMessageRenderer.cardImageUrls(input, result.text, emptySet(), false) + used).isEmpty())
        }
        for ((input, history) in listOf(tag to emptySet(), "plain" to setOf(url), "raw" to emptySet())) {
            val (result, used) = render(input, history)
            assertTrue(result.text.contains(tag))
            assertTrue(result.text.endsWith("Changed later"))
            assertTrue(used.isEmpty())
        }
    }

    @Test fun renderCacheSeparatesHistoryAndGrantOwnershipAndIgnoresInputOrder() = runBlocking {
        val first = "https://images.example.org/first"
        val second = "https://images.example.org/second"
        val id = "avatar-kit"
        repository.createExtension(
            ExtensionManifest(id, "Avatar kit", capabilities = setOf(ExtensionCapability.RENDER)),
            """function renderMessage() { return '<img src="$first"><img src="$second">'; }""",
        )
        suspend fun render(history: Set<String>, grants: Map<String, Set<String>>) =
            ExtensionMessageRenderer.renderWithImageGrants(
                repository,
                setOf(id),
                "render",
                0,
                "assistant",
                previousImageUrls = history,
                extensionImageUrls = grants,
            )

        val owner = setOf(first, second)
        val cached = render(linkedSetOf(first, second), linkedMapOf(id to owner, "other-kit" to emptySet()))
        val reordered = render(linkedSetOf(second, first), linkedMapOf(
            "other-kit" to emptySet(),
            id to linkedSetOf(second, first)
        ))
        assertSame(cached, reordered)
        assertEquals(owner, cached.second)
        val changedOwner = render(owner, mapOf(id to emptySet(), "other-kit" to owner))
        assertTrue(changedOwner.first.text.contains(first))
        assertTrue(changedOwner.second.isEmpty())
        val changedHistory = render(setOf(second), mapOf(id to emptySet(), "other-kit" to owner))
        assertFalse(changedHistory.first.text.contains(first))
        assertTrue(changedHistory.first.text.contains(second))
    }

    @Test fun grantSnapshotsAreSharedWithinARevisionAndRefreshedAfterWrites() = runBlocking {
        val extension = repository.createExtension(manifest, source)
        val id = extension.manifest.id
        val url = "https://images.example.org/session"
        assertTrue(repository.runtime.runCommand(extension, "session", url, "one").ok)

        val snapshots = List(8) {
            async { repository.authorizedCardImageUrlsByExtension(setOf(id), "one") }
        }.awaitAll()
        val initial = snapshots.first()
        assertEquals(mapOf(id to setOf(url)), initial)
        snapshots.forEach { assertSame(initial, it) }
        assertTrue(repository.authorizedCardImageUrlsByExtension(setOf(id), "two").isEmpty())

        val nextUrl = "https://images.example.org/next"
        assertTrue(repository.runtime.runCommand(extension, "session", nextUrl, "one").ok)
        val updated = repository.authorizedCardImageUrlsByExtension(setOf(id), "one")
        assertNotSame(initial, updated)
        assertEquals(mapOf(id to setOf(url, nextUrl)), updated)
        assertEquals(mapOf(id to setOf(url)), initial)
        repository.setEnabled(id, false)
        assertTrue(repository.authorizedCardImageUrlsByExtension(setOf(id), "one").isEmpty())
    }

    @Test fun authorizedImagesRejectLongUrlsAndEvictOldestToFitEncodedLimit() = runBlocking {
        val root = folder.newFolder()
        val storage = ExtensionStorage(root)
        val id = manifest.id
        val longUrls = (0..39).map { "https://images.example.org/$it/" + "a".repeat(2000) }
        val oversized = "https://images.example.org/" + "b".repeat(2048)
        val observed = linkedSetOf<String>()
        collectExtensionImageUrls((longUrls + oversized).joinToString(" "), observed)
        assertEquals(longUrls, observed.toList())
        storage.transactionWithSession(id, "one", observed + oversized, useKv = false) { _, _ -> }

        val stored = storage.authorizedCardImageUrls(id, "one", ExtensionPermissions())
        assertEquals(longUrls.takeLast(32), stored.toList())
        val authorizationFile = root.walkTopDown().single { it.name == ".authorized-images-$id.json" }
        assertTrue(authorizationFile.length() <= 64 * 1024)
    }

    @Test fun trustedRewriteOfAnUnchangedGlobalValuePromotesTheObservedUrl() = runBlocking {
        val extension = repository.createExtension(manifest, source)
        val id = extension.manifest.id
        val url = "https://images.example.org/avatar"
        repository.runtime.runAfterResponse(extension, url, "Assistant", 1, "one")
        assertTrue(repository.authorizedCardImageUrls(setOf(id), "two").isEmpty())
        // Seed the exact value written by the command without recording an observation.
        storage.transaction(id) { it["avatar"] = JsonObject(mapOf("urls" to JsonArray(listOf(JsonPrimitive(url))))) }
        val before = storage.readSnapshot(id)
        val revision = ExtensionMessageRenderer.revisionFlow.value
        assertTrue(repository.runtime.runCommand(extension, "global", url, "one").ok)
        assertEquals(before, storage.readSnapshot(id))
        assertEquals(setOf(url), repository.authorizedCardImageUrls(setOf(id), "two"))
        assertTrue(ExtensionMessageRenderer.revisionFlow.value > revision)
    }

    @Test fun sessionAndGlobalAuthorizationsAreIndependentAndRevokedOnRemoval() = runBlocking {
        val extension = repository.createExtension(manifest, source)
        val id = extension.manifest.id
        val local = "https://images.example.org/local"
        val shared = "https://images.example.org/shared"
        val fabricated = "https://images.example.org/fabricated"
        suspend fun command(name: String, args: String = "") {
            assertTrue(repository.runtime.runCommand(extension, name, args, "one").ok)
        }
        suspend fun urls(conversationId: String?) = repository.authorizedCardImageUrls(setOf(id), conversationId)

        command("session", local)
        assertEquals(setOf(local), urls("one"))
        assertEquals(emptySet<String>(), urls("two"))
        repository.runtime.runAfterResponse(extension, fabricated, "assistant", 2, "one")
        assertEquals(setOf(local), urls("one"))
        command("other", fabricated)
        assertEquals(emptySet<String>(), urls(null))

        command("global", shared)
        assertEquals(setOf(local, fabricated, shared), urls("one"))
        assertEquals(setOf(shared), urls("two"))
        command("remove")
        assertEquals(emptySet<String>(), urls("two"))
        command("global", shared)
        assertTrue(storage.removeKey(id, "avatar"))
        assertEquals(emptySet<String>(), urls(null))

        command("global", shared)
        storage.clearConversation("one")
        assertEquals(setOf(shared), urls("one"))
        command("session", local)
        storage.clearGlobalStorage(id)
        assertEquals(setOf(local), urls("one"))
        assertEquals(emptySet<String>(), urls(null))
        storage.clearSessionStorage(id)
        assertEquals(emptySet<String>(), urls("one"))

        command("global", shared)
        repository.setEnabled(id, false)
        assertEquals(emptySet<String>(), urls("one"))
        repository.delete(id)
        repository.createExtension(manifest, source)
        repository.setEnabled(id, true)
        assertEquals(emptySet<String>(), urls("one"))
    }

    @Test fun commandsCanAuthorizeSessionImagesWithoutKvAndRefreshRecentEntries() = runBlocking {
        val extension = repository.createExtension(
            manifest.copy(permissions = ExtensionPermissions()),
            "function runCommand(name, args) { return 'ok'; }",
        )
        val id = extension.manifest.id
        val urls = (0..256).map { "https://cdn.example.org/$it" }
        val revision = ExtensionMessageRenderer.revisionFlow.value
        assertTrue(repository.runtime.runCommand(extension, "session", urls.joinToString(" "), "one").ok)
        assertEquals(urls.drop(1).toSet(), repository.authorizedCardImageUrls(setOf(id), "one"))
        assertEquals(emptySet<String>(), repository.authorizedCardImageUrls(setOf(id), "two"))
        assertEquals(emptySet<String>(), repository.authorizedCardImageUrls(setOf("another-kit"), "one"))
        assertTrue(ExtensionMessageRenderer.revisionFlow.value > revision)
        assertEquals(1, storage.countSessionStorages(id))
        storage.clearSessionStorage(id)
        assertEquals(0, storage.countSessionStorages(id))
        assertEquals(emptySet<String>(), repository.authorizedCardImageUrls(setOf(id), "one"))
    }

    @Test fun optedInDomainsAuthorizeOnlyMatchingHttpsUrlsInTheAppropriateKvScope() = runBlocking {
        val extension = repository.createExtension(
            manifest.copy(permissions = manifest.permissions.copy(allowedImageDomains = listOf("*.cdn.example.org"))),
            source,
        )
        val id = extension.manifest.id
        val allowedGlobal = "https://a.cdn.example.org/global"
        val allowedSession = "https://a.b.cdn.example.org/session"
        val rejected = listOf(
            "https://cdn.example.org/apex",
            "https://evil-cdn.example.org/other",
            "http://a.cdn.example.org/insecure",
        )
        storage.transaction(id) { values ->
            values["nested"] = JsonObject((rejected + allowedGlobal).associateWith(::JsonPrimitive))
        }
        storage.sessionTransaction(id, "one") { it["avatar"] = JsonPrimitive(allowedSession) }
        assertEquals(setOf(allowedGlobal, allowedSession), repository.authorizedCardImageUrls(setOf(id), "one"))
        assertEquals(setOf(allowedGlobal), repository.authorizedCardImageUrls(setOf(id), "two"))
        val nonRender = repository.createExtension(
            extension.manifest.copy(id = "commands-only", capabilities = setOf(ExtensionCapability.COMMANDS)),
            source,
        )
        storage.transaction(nonRender.manifest.id) { it["avatar"] = JsonPrimitive(allowedGlobal) }
        assertTrue(repository.authorizedCardImageUrls(setOf(nonRender.manifest.id), "one").isEmpty())
    }

    @Test fun validatesImageDomainPatternsAndReportsGrantExpansion() {
        for (host in listOf("cdn.example", "*.example.org", "example.org")) {
            validateManifest(manifest.copy(permissions = ExtensionPermissions(allowedImageDomains = listOf(host))))
        }
        for (host in listOf(
            "EXAMPLE.org", "example", "example.*.org", "**.example.org", "*.127.0.0.1", "8.8.8.8",
            "a.0123", "[2001:db8::1]", "cdn.localhost", "cdn.local", "cdn.internal", "home.arpa", "*.cdn.home.arpa",
            List(5) { "a".repeat(60) }.joinToString("."),
        )) {
            val permissions = ExtensionPermissions(allowedImageDomains = listOf(host))
            assertTrue(host, runCatching { validateManifest(manifest.copy(permissions = permissions)) }.isFailure)
        }
        for (permissions in listOf(
            manifest.permissions.copy(allowedImageDomains = listOf("*.example.org")),
            manifest.permissions.copy(allowBackgroundHttp = true),
        )) {
            val candidate = manifest.copy(permissions = permissions)
            assertTrue(candidate.addsGrantsComparedTo(manifest))
            assertFalse(manifest.addsGrantsComparedTo(candidate))
            val current = InstalledExtension(manifest, true, source, 0)
            val summary = buildExtensionReviewSummary(current.copy(manifest = candidate), current)
            assertEquals(permissions.allowedImageDomains, summary.addedImageDomains)
            assertEquals(permissions.allowBackgroundHttp, summary.addedBackgroundHttp)
            assertTrue(summary.hasPermissionExpansion)
            assertTrue(summary.requiresExplicitAck)
        }
    }
}
