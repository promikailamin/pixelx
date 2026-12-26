package pro.pixelx.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import pro.pixelx.Builder
import pro.pixelx.project.Projects
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.FloatingActionButton
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Add
import top.yukonga.miuix.kmp.icon.extended.Delete
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog
import java.io.File
import java.io.IOException

private class Entry(val dir: File, val label: String, val packageName: String)

private fun list(root: File): List<Entry> =
    root.listFiles { f -> f.isDirectory }.orEmpty()
        .sortedByDescending { it.lastModified() }
        .map { Entry(it, Projects.label(it), Projects.packageName(it)) }

@Composable
fun HomeScreen(root: File, onOpen: (File) -> Unit) {
    var revision by remember { mutableIntStateOf(0) }
    val projects = remember(revision) { list(root) }
    var creating by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Entry?>(null) }
    val context = LocalContext.current

    Scaffold(
        topBar = { SmallTopAppBar(title = "PixelX") },
        floatingActionButton = {
            FloatingActionButton(onClick = { creating = true }) {
                Icon(MiuixIcons.Add, "New project", tint = MiuixTheme.colorScheme.onPrimary)
            }
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { SmallTitle(if (projects.isEmpty()) "No projects yet. Tap + to create one." else "Projects") }
            items(projects, key = { it.dir.name }) { entry ->
                Card(Modifier.fillMaxWidth()) {
                    BasicComponent(
                        title = entry.label,
                        summary = entry.packageName.ifEmpty { entry.dir.name },
                        onClick = { onOpen(entry.dir) },
                        endActions = {
                            IconButton(onClick = { deleting = entry }) {
                                Icon(MiuixIcons.Delete, "Delete ${entry.label}")
                            }
                        },
                    )
                }
            }
        }
    }

    if (creating) {
        NewProjectDialog(root, onDismiss = { creating = false }) { dir ->
            creating = false
            onOpen(dir)
        }
    }

    deleting?.let { entry ->
        ConfirmDialog(
            title = "Delete ${entry.label}?",
            summary = "All of its files are removed. This can't be undone.",
            confirm = "Delete",
            onDismiss = { deleting = null },
        ) {
            if (!(Builder.is_busy() && Builder.latest_project() == entry.dir.absolutePath)) {
                try {
                    Projects.delete(entry.dir)
                    Projects.delete(File(context.filesDir, "work/${entry.dir.name}"))
                } catch (e: IOException) {
                    android.widget.Toast.makeText(context, "Delete failed: ${e.message}", android.widget.Toast.LENGTH_LONG).show()
                }
            }
            deleting = null
            revision++
        }
    }
}

@Composable
private fun NewProjectDialog(root: File, onDismiss: () -> Unit, onCreated: (File) -> Unit) {
    val label = rememberTextFieldState("My App")
    val packageName = rememberTextFieldState("com.example.myapp")
    var androidx by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    val packageError = Projects.packageError(packageName.text.toString().trim())

    WindowDialog(show = true, title = "New project", onDismissRequest = onDismiss) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TextField(state = label, modifier = Modifier.fillMaxWidth(), label = "App name")
            TextField(state = packageName, modifier = Modifier.fillMaxWidth(), label = "Package name")
            (failure ?: packageError)?.let {
                Text(it, color = MiuixTheme.colorScheme.error, fontSize = 13.sp)
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Use AndroidX (AppCompat)", Modifier.weight(1f))
                Switch(checked = androidx, onCheckedChange = { androidx = it })
            }
            DialogButtons(
                confirm = "Create",
                onDismiss = onDismiss,
                enabled = packageError == null && label.text.isNotBlank(),
                onConfirm = {
                    try {
                        onCreated(Projects.create(root, label.text.toString(), packageName.text.toString(), androidx))
                    } catch (e: IOException) {
                        failure = e.message
                    }
                },
            )
        }
    }
}
