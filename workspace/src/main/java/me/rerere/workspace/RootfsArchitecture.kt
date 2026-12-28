package me.rerere.workspace

import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path

internal enum class RootfsArchitecture(val imageArch: String, private val elfMachine: Int) {
    ARM64("arm64", 183),
    X86_64("amd64", 62);

    val defaultUrl: String
        get() = "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/ubuntu-base-24.04.3-base-$imageArch.tar.gz"

    companion object {
        fun forProcess(arch: String = System.getProperty("os.arch").orEmpty()): RootfsArchitecture? = when (arch) {
            "aarch64", "arm64", "arm64-v8a" -> ARM64
            "amd64", "x86_64" -> X86_64
            else -> null
        }

        fun requireCompatible(linuxDir: File) {
            val expected = forProcess() ?: return
            // PRoot 首先执行 /usr/bin/env；自定义镜像的下载地址不一定包含架构。
            val machine = try {
                linuxDir.resolveGuestEnv()?.elfMachine()
            } catch (_: IOException) {
                null
            }
            val actual = entries.firstOrNull { it.elfMachine == machine } ?: return
            if (actual != expected) {
                throw RootfsArchitectureMismatchException(actual.imageArch, expected.imageArch)
            }
        }
    }
}

class RootfsArchitectureMismatchException internal constructor(val imageArch: String, val requiredArch: String) :
    IllegalStateException(
        "The Linux image uses $imageArch, but this device requires $requiredArch. " +
            "Select a $requiredArch Rootfs image in the workspace settings."
    )

// Alpine 的 env 可能指向 /bin/busybox。绝对软链的目标也从 Rootfs 根目录开始解析。
private fun File.resolveGuestEnv(): Path? {
    val root = canonicalFile.toPath()
    var directory = root
    val segments = ArrayDeque(listOf("usr", "bin", "env"))
    var links = 0
    while (segments.isNotEmpty()) {
        when (val segment = segments.removeFirst()) {
            "." -> Unit
            ".." -> if (directory != root) directory = directory.parent
            else -> {
                val entry = directory.resolve(segment)
                if (Files.isSymbolicLink(entry)) {
                    if (++links > 40) return null
                    val target = Files.readSymbolicLink(entry)
                    if (target.root != null) directory = root
                    target.reversed().forEach { segments.addFirst(it.toString()) }
                } else {
                    directory = entry
                }
            }
        }
    }
    val entry = directory.toRealPath()
    return entry.takeIf { it.startsWith(root) && Files.isRegularFile(it) }
}

private fun Path.elfMachine(): Int? {
    val header = ByteArray(20)
    DataInputStream(Files.newInputStream(this)).use { it.readFully(header) }
    if (!header.copyOfRange(0, 4).contentEquals(byteArrayOf(0x7f, 0x45, 0x4c, 0x46))) return null
    val byteOrder = when (header[5].toInt()) {
        1 -> ByteOrder.LITTLE_ENDIAN
        2 -> ByteOrder.BIG_ENDIAN
        else -> return null
    }
    return ByteBuffer.wrap(header).order(byteOrder).getShort(18).toUShort().toInt()
}
