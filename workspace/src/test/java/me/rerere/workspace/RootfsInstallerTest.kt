package me.rerere.workspace

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.util.zip.GZIPOutputStream

class RootfsInstallerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `default Ubuntu image matches each supported process architecture`() {
        val base = "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/ubuntu-base-24.04.3-base-"
        assertEquals("${base}arm64.tar.gz", RootfsInstaller.defaultUrl("aarch64"))
        assertEquals("${base}amd64.tar.gz", RootfsInstaller.defaultUrl("x86_64"))
        assertEquals(RootfsInstaller.defaultUrl("x86_64"), RootfsInstaller.defaultUrl("amd64"))
    }

    @Test
    fun `install rejects incompatible ELF before replacing the previous rootfs`() {
        val manager = WorkspaceManager(tmp.newFolder())
        val root = "test-workspace"
        manager.ensureWorkspace(root)
        val linuxDir = manager.linuxDir(root)
        val existing = File(linuxDir, "existing.txt").apply { writeText("keep") }
        val userFile = File(manager.filesDir(root), "document.txt").apply { writeText("workspace") }
        val outside = File(tmp.newFolder(), "unrelated.txt").apply { writeText("unrelated") }
        val expected = checkNotNull(RootfsArchitecture.forProcess())
        val archive = ByteArrayOutputStream()
        GZIPOutputStream(archive).use { out ->
            // Android 和 Unix 允许无特权创建目录软链，Windows CI 可能没有该权限。
            if (File.separatorChar == '/') {
                out.writeTarEntry("link-to-old", '2', byteArrayOf(), linuxDir.absolutePath)
                out.writeTarEntry("link-to-files", '2', byteArrayOf(), userFile.parent)
                out.writeTarEntry("link-to-other", '2', byteArrayOf(), outside.parent)
            }
            out.writeTarEntry("usr/bin/env", '0', incompatibleElfHeader(expected))
            out.write(ByteArray(TAR_BLOCK * 2))
        }

        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().body(Buffer().write(archive.toByteArray())).build())
            assertThrows(RootfsArchitectureMismatchException::class.java) {
                RootfsInstaller(manager).install(root, server.url("/rootfs.tar.gz").toString())
            }
        }

        assertEquals("keep", existing.readText())
        assertEquals("workspace", userFile.readText())
        assertEquals("unrelated", outside.readText())
        assertFalse(File(manager.tempDir(root), "rootfs-staging").exists())
        assertFalse(File(linuxDir, "usr/bin/env").exists())
    }

    @Test
    fun `extract skips OTHER entry data exactly once`() {
        // OTHER 条目 (如 GNU sparse) 带 size>0 数据区, 双重 skip 会让后续 header 错位
        val archive = tmp.newFile("rootfs.tar.gz")
        GZIPOutputStream(archive.outputStream()).use { out ->
            out.writeTarEntry("a.txt", '0', "hello".toByteArray())
            out.writeTarEntry("sparse.bin", 'S', ByteArray(700) { 1 })
            out.writeTarEntry("b.txt", '0', "world".toByteArray())
            out.write(ByteArray(TAR_BLOCK * 2))
        }

        val target = tmp.newFolder("out")
        createInstaller().extractTar(archive, target) {}

        assertEquals("hello", File(target, "a.txt").readText())
        assertEquals("world", File(target, "b.txt").readText())
        assertFalse(File(target, "sparse.bin").exists())
    }

    @Test
    fun `extract handles directories and zero size entries`() {
        val archive = tmp.newFile("rootfs.tar.gz")
        GZIPOutputStream(archive.outputStream()).use { out ->
            out.writeTarEntry("dir/", '5', ByteArray(0))
            out.writeTarEntry("dir/file.txt", '0', "content".toByteArray())
            out.write(ByteArray(TAR_BLOCK * 2))
        }

        val target = tmp.newFolder("out")
        createInstaller().extractTar(archive, target) {}

        assertEquals(true, File(target, "dir").isDirectory)
        assertEquals("content", File(target, "dir/file.txt").readText())
    }

    @Test
    fun `extract handles alpine style rootfs`() {
        // Alpine minirootfs 以根目录条目 "./" 开头, 且 /bin/sh 是指向 /bin/busybox 的绝对路径软链
        val archive = tmp.newFile("rootfs.tar.gz")
        GZIPOutputStream(archive.outputStream()).use { out ->
            out.writeTarEntry("./", '5', ByteArray(0))
            out.writeTarEntry("./bin/", '5', ByteArray(0))
            out.writeTarEntry("./bin/busybox", '0', "busybox".toByteArray())
            out.writeTarEntry("./bin/sh", '2', ByteArray(0), linkName = "/bin/busybox")
            out.write(ByteArray(TAR_BLOCK * 2))
        }

        val target = tmp.newFolder("out")
        createInstaller().extractTar(archive, target) {}

        assertEquals("busybox", File(target, "bin/busybox").readText())
        assertEquals("/bin/busybox", Files.readSymbolicLink(File(target, "bin/sh").toPath()).toString())
        assertTrue(WorkspaceManager.isUsableRootfs(target))
        assertEquals("/bin/sh", WorkspaceManager.rootfsShell(target))

        File(target, "bin/bash").writeText("bash")
        assertEquals("/bin/bash", WorkspaceManager.rootfsShell(target))
    }

    @Test
    fun `extract does not follow dangling absolute symlink when overwritten by file`() {
        val outsideDir = tmp.newFolder("outside")
        val outsideCanary = File(outsideDir, "outside_probe.txt")
        val archive = tmp.newFile("dangling-symlink.tar.gz")
        GZIPOutputStream(archive.outputStream()).use { out ->
            out.writeTarEntry("probe_link", '2', ByteArray(0), linkName = outsideCanary.absolutePath)
            out.writeTarEntry("probe_link", '0', "inert-marker\n".toByteArray())
            out.write(ByteArray(TAR_BLOCK * 2))
        }

        val target = tmp.newFolder("out")
        createInstaller().extractTar(archive, target) {}

        assertFalse(outsideCanary.exists())
        val extracted = File(target, "probe_link")
        assertFalse(Files.isSymbolicLink(extracted.toPath()))
        assertEquals("inert-marker\n", extracted.readText())
    }

    @Test
    fun `extract rejects file nested under absolute directory symlink`() {
        val outsideDir = tmp.newFolder("outside-dir")
        val outsideFile = File(outsideDir, "escaped.txt")
        val archive = tmp.newFile("dir-symlink.tar.gz")
        GZIPOutputStream(archive.outputStream()).use { out ->
            out.writeTarEntry("escape_dir", '2', ByteArray(0), linkName = outsideDir.absolutePath)
            out.writeTarEntry("escape_dir/escaped.txt", '0', "payload".toByteArray())
            out.write(ByteArray(TAR_BLOCK * 2))
        }

        val target = tmp.newFolder("out")
        assertThrows(IllegalArgumentException::class.java) {
            createInstaller().extractTar(archive, target) {}
        }

        assertFalse(outsideFile.exists())
    }

    @Test
    fun `extract rejects directory entry overwriting existing symlink`() {
        val outsideDir = tmp.newFolder("outside-dir-conflict")
        val archive = tmp.newFile("dir-conflict.tar.gz")
        GZIPOutputStream(archive.outputStream()).use { out ->
            out.writeTarEntry("dir_link", '2', ByteArray(0), linkName = outsideDir.absolutePath)
            out.writeTarEntry("dir_link/", '5', ByteArray(0))
            out.write(ByteArray(TAR_BLOCK * 2))
        }

        val target = tmp.newFolder("out")
        assertThrows(IllegalArgumentException::class.java) {
            createInstaller().extractTar(archive, target) {}
        }
    }

    @Test
    fun `extract rejects hard link to symlink or through symlink ancestor`() {
        val outsideDir = tmp.newFolder("outside-hardlink")
        val outsideFile = File(outsideDir, "secret.txt").apply {
            writeText("secret")
        }
        val directSymlinkArchive = tmp.newFile("hardlink-symlink.tar.gz")
        GZIPOutputStream(directSymlinkArchive.outputStream()).use { out ->
            out.writeTarEntry("escape_link", '2', ByteArray(0), linkName = outsideFile.absolutePath)
            out.writeTarEntry("copied.txt", '1', ByteArray(0), linkName = "escape_link")
            out.write(ByteArray(TAR_BLOCK * 2))
        }

        val target1 = tmp.newFolder("out-hl-1")
        assertThrows(IllegalArgumentException::class.java) {
            createInstaller().extractTar(directSymlinkArchive, target1) {}
        }
        assertFalse(File(target1, "copied.txt").exists())

        val ancestorSymlinkArchive = tmp.newFile("hardlink-ancestor.tar.gz")
        GZIPOutputStream(ancestorSymlinkArchive.outputStream()).use { out ->
            out.writeTarEntry("dir_link", '2', ByteArray(0), linkName = outsideDir.absolutePath)
            out.writeTarEntry("copied.txt", '1', ByteArray(0), linkName = "dir_link/secret.txt")
            out.write(ByteArray(TAR_BLOCK * 2))
        }

        val target2 = tmp.newFolder("out-hl-2")
        assertThrows(IllegalArgumentException::class.java) {
            createInstaller().extractTar(ancestorSymlinkArchive, target2) {}
        }
        assertFalse(File(target2, "copied.txt").exists())
    }

    private fun createInstaller() = RootfsInstaller(WorkspaceManager(tmp.newFolder()))

    private fun OutputStream.writeTarEntry(name: String, type: Char, data: ByteArray, linkName: String = "") {
        val header = ByteArray(TAR_BLOCK)
        name.toByteArray(Charsets.UTF_8).copyInto(header, 0)
        "0000755".toByteArray().copyInto(header, 100)
        data.size.toLong().toOctalField().copyInto(header, 124)
        header[156] = type.code.toByte()
        val linkBytes = linkName.toByteArray(Charsets.UTF_8)
        if (linkBytes.size > 100) {
            writeTarEntry("././@LongLink", 'K', linkBytes + 0.toByte())
        } else {
            linkBytes.copyInto(header, 157)
        }
        write(header)
        write(data)
        val padding = (TAR_BLOCK - data.size % TAR_BLOCK) % TAR_BLOCK
        write(ByteArray(padding))
    }

    private fun Long.toOctalField(): ByteArray =
        toString(8).padStart(11, '0').toByteArray(Charsets.UTF_8)

    companion object {
        private const val TAR_BLOCK = 512
    }
}

internal fun incompatibleElfHeader(expected: RootfsArchitecture): ByteArray = ByteArray(64).apply {
    byteArrayOf(0x7f, 0x45, 0x4c, 0x46, 2, 1, 1).copyInto(this)
    this[18] = if (expected == RootfsArchitecture.X86_64) 183.toByte() else 62
}
