package me.rerere.rikkahub.enhancement.extensions

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.file.Files

@RunWith(AndroidJUnit4::class)
class ExtensionProjectRuntimeTest {
    @Test fun nativeModulesLoadLockedLibrariesAndResourcesWithHostBindingsHidden() = runBlocking {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val root = Files.createTempDirectory(cache.toPath(), "extension-modules-").toFile()
        try {
            val repo = ExtensionRepository(root.resolve("extensions"), ExtensionStorage(root.resolve("kv")))
            val manifest = ExtensionManifest("android-kit", "Host", moduleMode = ExtensionModuleMode.ESM)
            val library = repo.createProject(
                manifest.copy(id = "android-lib", kind = ExtensionKind.LIBRARY),
                "export {format} from './src/format.js'",
            ) {
                createFile("src/format.js", """
                    import data from '../info.json' with {type:'json'}
                    import css from './main.css' with {type:'text'}
                    const hidden = typeof __extLog
                    export const format = () => [RikkaExt.extension.id, hidden, data.x, css].join('|')
                """.trimIndent())
                createFile("info.json", """{"x":"你好"}""")
                createFile("src/main.css", "p{}")
            }
            val host = repo.createProject(
                manifest.copy(entry = "目录/入口.js", capabilities = setOf(ExtensionCapability.RENDER)),
                "import {format} from '@lib/android-lib'; export const renderMessage = () => format()",
            ) { lockLibrary(library.manifest.id, library.contentDigest) }
            repo.delete(library.manifest.id)
            assertTrue(runCatching { repo.updateSource(manifest.id, "import '../missing.js'") }.isFailure)
            assertEquals("android-kit|undefined|你好|p{}", repo.runtime.runRender(host, "", 0, "assistant"))
        } finally {
            root.deleteRecursively()
        }
    }
}
