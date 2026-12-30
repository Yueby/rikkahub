package me.rerere.rikkahub.ui.components.richtext

import me.rerere.rikkahub.ui.context.WorkspaceFileLink
import me.rerere.rikkahub.ui.context.isWorkspaceFileLink
import me.rerere.rikkahub.ui.context.parseWorkspaceFileLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceFileLinkTest {
    @Test
    fun `workspace links produce paths relative to the active workspace`() {
        val links = mapOf(
            "sandbox:/workspace/a/b.pdf" to "a/b.pdf",
            "sandbox:///workspace/a/b.pdf" to "a/b.pdf",
            "sandbox:/workspace/%E6%B5%8B%E8%AF%95%201.txt" to "测试 1.txt",
            "sandbox:/generated/a+b%23c.txt?download=1#fragment" to "generated/a+b#c.txt",
            "sandbox:generated/report.md" to "generated/report.md",
            "/workspace/report.md" to "report.md",
            "file:///workspace/out.csv" to "out.csv",
            "sandbox:/workspace/%252e%252e.txt" to "%2e%2e.txt",
        )
        links.forEach { (link, path) ->
            assertEquals(link, WorkspaceFileLink(path), parseWorkspaceFileLink(link))
        }
    }

    @Test
    fun `ordinary links remain eligible for the default handler`() {
        listOf(
            "https://example.com/workspace/report.md",
            "http://example.com/",
            "mailto:user@example.com",
            "//example.com/workspace/report.md",
        ).forEach { link ->
            assertFalse(link, isWorkspaceFileLink(link, hasWorkspace = true))
            assertNull(link, parseWorkspaceFileLink(link))
        }
    }

    @Test
    fun `outside local paths are intercepted but never exported`() {
        listOf(
            "/workspaces/report.md",
            "file:///etc/report.md",
            "/etc/passwd",
            "file:/data/outside.png",
        ).forEach { link ->
            assertTrue(link, isWorkspaceFileLink(link, hasWorkspace = true))
            assertNull(link, parseWorkspaceFileLink(link))
        }
    }

    @Test
    fun `custom ssh workspace roots resolve absolute sandbox and file links`() {
        val sshRoot = "/home/alice/project"
        val links = mapOf(
            "/home/alice/project/report.pdf" to "report.pdf",
            "sandbox:/home/alice/project/out/chart%201.png" to "out/chart 1.png",
            "sandbox:///home/alice/project/report.pdf" to "report.pdf",
            "file:///home/alice/project/data.csv" to "data.csv",
            "sandbox:sub/notes.md" to "sub/notes.md",
        )
        links.forEach { (link, expected) ->
            assertEquals(link, WorkspaceFileLink(expected), parseWorkspaceFileLink(link, sshRoot))
        }
        assertNull(parseWorkspaceFileLink("/home/alice/project2/report.pdf", sshRoot))
        assertNull(parseWorkspaceFileLink("/workspace/report.pdf", sshRoot))
        assertEquals(WorkspaceFileLink(null), parseWorkspaceFileLink("/home/alice/project", sshRoot))
        assertEquals(WorkspaceFileLink(null), parseWorkspaceFileLink("/home/alice/project/../secret.txt", sshRoot))
        assertEquals(WorkspaceFileLink("out.png"), parseWorkspaceFileLink("/home/a%20b/out.png", "/home/a b/"))
        assertEquals(WorkspaceFileLink("out.png"), parseWorkspaceFileLink("/out.png", "/"))
    }

    @Test
    fun `unsafe workspace links are recognized but cannot be exported`() {
        listOf(
            "sandbox:/workspace/../../etc/passwd",
            "sandbox:/workspace/%2e%2E%2Foutside.txt",
            "sandbox:/workspace/%20../outside.txt",
            "sandbox:/workspace/dir%5C..%5Cfile.txt",
            "/workspace/file%00.txt",
            "/workspace/file%2",
            "sandbox://host/workspace/file.txt",
            "file:///workspace/../file.txt",
            "file:///workspace/%2E%2e/secret.png",
            "/workspace/%2Fetc%2Fpasswd",
            "/workspace",
        ).forEach { link ->
            assertTrue(link, isWorkspaceFileLink(link, hasWorkspace = true))
            assertEquals(link, WorkspaceFileLink(null), parseWorkspaceFileLink(link))
        }
    }
}
