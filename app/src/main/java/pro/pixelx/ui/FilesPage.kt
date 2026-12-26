package pro.pixelx.ui

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import pro.pixelx.editor.CodeView
import pro.pixelx.project.Projects
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.File as FileIcon
import top.yukonga.miuix.kmp.icon.extended.Folder
import top.yukonga.miuix.kmp.icon.extended.More
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog
import java.io.File
import java.io.IOException

private class Node(val file: File, val depth: Int, val directory: Boolean)

private enum class Action { MENU, NEW_FILE, NEW_FOLDER, RENAME, DELETE }

private fun flatten(dir: File, depth: Int, expanded: Set<String>, out: MutableList<Node>) {
    dir.listFiles().orEmpty()
        .sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
        .forEach { file ->
            val directory = file.isDirectory
            out.add(Node(file, depth, directory))
            if (directory && file.path in expanded) flatten(file, depth + 1, expanded, out)
        }
}

/** Every folder is open on first show, like a fresh project tree. */
private fun folders(dir: File): Set<String> =
    dir.walkTopDown().maxDepth(8).filter { it.isDirectory }.map { it.path }.toSet()

@Composable
fun FilesPage(workspace: Workspace) {
    val context = LocalContext.current
    var expanded by remember(workspace) { mutableStateOf(folders(workspace.project)) }
    val nodes = remember(workspace.treeRevision, expanded) {
        buildList { flatten(workspace.project, 0, expanded, this) }
    }
    var target by remember { mutableStateOf<File?>(null) }
    var action by remember { mutableStateOf(Action.MENU) }

    fun done() {
        target = null
        action = Action.MENU
        workspace.treeRevision++
    }

    fun fail(message: String) = Toast.makeText(context, message, Toast.LENGTH_LONG).show()

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                TextButton("New file", { target = workspace.project; action = Action.NEW_FILE }, Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                TextButton("New folder", { target = workspace.project; action = Action.NEW_FOLDER }, Modifier.weight(1f))
            }
        }
        items(nodes, key = { it.file.path }) { node ->
            Row(
                Modifier.fillMaxWidth()
                    .clickable {
                        if (node.directory) {
                            val path = node.file.path
                            expanded = if (path in expanded) expanded - path else expanded + path
                        } else {
                            workspace.open(node.file) { CodeView(context) }
                        }
                    }
                    .padding(start = (16 + node.depth * 18).dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    if (node.directory) MiuixIcons.Folder else MiuixIcons.FileIcon,
                    null,
                    Modifier.size(20.dp),
                    tint = if (node.directory) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.width(10.dp))
                Text(node.file.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                IconButton(onClick = { target = node.file; action = Action.MENU }) {
                    Icon(MiuixIcons.More, "Actions for ${node.file.name}", Modifier.size(20.dp))
                }
            }
        }
    }

    val file = target ?: return
    when (action) {
        Action.MENU -> WindowDialog(show = true, title = file.name, onDismissRequest = { done() }) {
            Column {
                if (file.isDirectory) {
                    TextButton("New file here", { action = Action.NEW_FILE }, Modifier.fillMaxWidth())
                    TextButton("New folder here", { action = Action.NEW_FOLDER }, Modifier.fillMaxWidth())
                }
                TextButton("Rename", { action = Action.RENAME }, Modifier.fillMaxWidth())
                TextButton("Delete", { action = Action.DELETE }, Modifier.fillMaxWidth())
                TextButton("Cancel", { done() }, Modifier.fillMaxWidth())
            }
        }

        Action.NEW_FILE, Action.NEW_FOLDER -> {
            val folder = action == Action.NEW_FOLDER
            NameDialog(if (folder) "New folder" else "New file", "", "Create", { done() }) { name ->
                val created = File(file, name)
                when {
                    !Projects.validFileName(name) -> fail("That name can't be used")
                    created.exists() -> fail("$name already exists")
                    else -> {
                        try {
                            if (folder) {
                                if (!created.mkdir()) throw IOException("could not create the folder")
                            } else {
                                created.writeText(Projects.template(workspace.project, created))
                                workspace.open(created) { CodeView(context) }
                            }
                            expanded = expanded + file.path + (if (folder) setOf(created.path) else emptySet())
                        } catch (e: IOException) {
                            fail("Failed: ${e.message}")
                        }
                        done()
                    }
                }
            }
        }

        Action.RENAME -> NameDialog("Rename", file.name, "Rename", { done() }) { name ->
            val renamed = File(file.parentFile, name)
            if (!Projects.validFileName(name) || renamed.exists()) {
                fail("That name can't be used")
            } else {
                workspace.closeUnder(file)
                if (file.renameTo(renamed)) expanded = expanded + folders(renamed) else fail("Rename failed")
                done()
            }
        }

        Action.DELETE -> ConfirmDialog("Delete ${file.name}?", "This can't be undone.", "Delete", { done() }) {
            workspace.closeUnder(file)
            try {
                Projects.delete(file)
            } catch (e: IOException) {
                fail("Delete failed: ${e.message}")
            }
            done()
        }
    }
}
