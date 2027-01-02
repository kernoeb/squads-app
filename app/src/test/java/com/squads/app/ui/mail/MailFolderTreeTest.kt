package com.squads.app.ui.mail

import com.squads.app.data.MailFolder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MailFolderTreeTest {
    private val sampleTree =
        listOf(
            MailFolder(id = "inbox", displayName = "Inbox", childFolderCount = 2, depth = 0),
            MailFolder(id = "clients", displayName = "Clients", parentFolderId = "inbox", childFolderCount = 1, depth = 1),
            MailFolder(id = "acme", displayName = "Acme", parentFolderId = "clients", depth = 2),
            MailFolder(id = "alerts", displayName = "Alerts", parentFolderId = "inbox", depth = 1),
            MailFolder(id = "sent", displayName = "Sent Items", depth = 0),
        )

    @Test
    fun `topLevelFolders and childFoldersOf return direct hierarchy`() {
        assertEquals(listOf("inbox", "sent"), topLevelFolders(sampleTree).map { it.id })
        assertEquals(listOf("clients", "alerts"), childFoldersOf(sampleTree, "inbox").map { it.id })
        assertEquals(listOf("acme"), childFoldersOf(sampleTree, "clients").map { it.id })
        assertEquals(emptyList<String>(), childFoldersOf(sampleTree, "sent").map { it.id })
    }

    @Test
    fun `folderPath rootFolderId and ancestorIds resolve nested selections`() {
        assertEquals(listOf("inbox", "clients", "acme"), folderPath(sampleTree, "acme").map { it.id })
        assertEquals("inbox", rootFolderId(sampleTree, "acme"))
        assertEquals(setOf("inbox", "clients"), ancestorIds(sampleTree, "acme"))
        assertEquals(emptySet<String>(), ancestorIds(sampleTree, "inbox"))
        assertEquals(emptyList<MailFolder>(), folderPath(sampleTree, null))
        assertEquals(emptyList<MailFolder>(), folderPath(sampleTree, "missing"))
    }

    @Test
    fun `visibleTreeRows hides descendants until every ancestor is expanded`() {
        assertEquals(
            listOf("inbox", "sent"),
            visibleTreeRows(sampleTree, emptySet()).map { it.id },
        )
        assertEquals(
            listOf("inbox", "clients", "alerts", "sent"),
            visibleTreeRows(sampleTree, setOf("inbox")).map { it.id },
        )
        assertEquals(
            listOf("inbox", "clients", "acme", "alerts", "sent"),
            visibleTreeRows(sampleTree, setOf("inbox", "clients")).map { it.id },
        )
        // Expanding only a child without expanding its parent keeps the subtree hidden.
        assertEquals(
            listOf("inbox", "sent"),
            visibleTreeRows(sampleTree, setOf("clients")).map { it.id },
        )
    }

    @Test
    fun `folderPath and visibleTreeRows terminate on cyclic parent references`() {
        val cyclic =
            listOf(
                MailFolder(id = "a", displayName = "A", parentFolderId = "b", depth = 1),
                MailFolder(id = "b", displayName = "B", parentFolderId = "a", depth = 1),
            )
        assertEquals(listOf("b", "a"), folderPath(cyclic, "a").map { it.id })
        assertEquals(emptyList<MailFolder>(), visibleTreeRows(cyclic, setOf("a", "b")))
    }

    @Test
    fun `parentIdsWithChildren returns all parents present in tree`() {
        assertEquals(setOf("inbox", "clients"), parentIdsWithChildren(sampleTree))
    }
}
