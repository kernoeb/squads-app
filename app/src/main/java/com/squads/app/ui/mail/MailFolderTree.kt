package com.squads.app.ui.mail

import com.squads.app.data.MailFolder

/** Returns top-level folders (those without a parent in the loaded tree). */
fun topLevelFolders(folders: List<MailFolder>): List<MailFolder> = folders.filter { it.parentFolderId == null }

/** Returns direct child folders of [parentId] in server/tree order. */
fun childFoldersOf(
    folders: List<MailFolder>,
    parentId: String,
): List<MailFolder> = folders.filter { it.parentFolderId == parentId }

/** Returns the path from the root folder down to [folderId], guarded against cycles. */
fun folderPath(
    folders: List<MailFolder>,
    folderId: String?,
): List<MailFolder> {
    if (folderId == null) return emptyList()
    val byId = folders.associateBy { it.id }
    val path = mutableListOf<MailFolder>()
    val seen = mutableSetOf<String>()
    var current = byId[folderId]
    while (current != null && seen.add(current.id)) {
        path.add(current)
        current = current.parentFolderId?.let(byId::get)
    }
    return path.reversed()
}

/** Returns the top-level ancestor folder ID containing [folderId], or null if missing. */
fun rootFolderId(
    folders: List<MailFolder>,
    folderId: String?,
): String? = folderPath(folders, folderId).firstOrNull()?.id

/** Returns the IDs of all strict ancestors of [folderId]. */
fun ancestorIds(
    folders: List<MailFolder>,
    folderId: String?,
): Set<String> =
    folderPath(folders, folderId)
        .dropLast(1)
        .map { it.id }
        .toSet()

/** Returns the IDs of all folders that have at least one loaded child folder. */
fun parentIdsWithChildren(folders: List<MailFolder>): Set<String> = folders.mapNotNull { it.parentFolderId }.toSet()

/** Returns folders whose every strict ancestor is in [expandedIds] (top-level folders always included). */
fun visibleTreeRows(
    folders: List<MailFolder>,
    expandedIds: Set<String>,
): List<MailFolder> {
    val byId = folders.associateBy { it.id }
    return folders.filter { folder ->
        val seen = mutableSetOf(folder.id)
        var parentId = folder.parentFolderId
        var visible = true
        while (parentId != null) {
            if (!seen.add(parentId)) {
                visible = false
                break
            }
            if (parentId !in expandedIds) {
                visible = false
                break
            }
            parentId = byId[parentId]?.parentFolderId
        }
        visible
    }
}
