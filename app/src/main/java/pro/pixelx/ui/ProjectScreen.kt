package pro.pixelx.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import pro.pixelx.project.Projects
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.TabRow
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.icon.extended.Close
import top.yukonga.miuix.kmp.icon.extended.Play
import java.io.File

@Composable
fun ProjectScreen(workspace: Workspace, onClose: () -> Unit, onInstall: (File) -> Unit) {
    val title = remember(workspace, workspace.treeRevision, workspace.editorRevision) {
        Projects.label(workspace.project)
    }
    val focus = LocalFocusManager.current
    BackHandler {
        if (workspace.page == Workspace.PAGE_FILES) onClose() else workspace.page = Workspace.PAGE_FILES
    }

    Scaffold(
        topBar = {
            SmallTopAppBar(
                title = title,
                navigationIcon = {
                    IconButton(onClick = onClose) { Icon(MiuixIcons.Back, "Projects") }
                },
                actions = {
                    IconButton(onClick = { if (workspace.building) workspace.cancel() else workspace.build() }) {
                        if (workspace.building) Icon(MiuixIcons.Close, "Cancel build")
                        else Icon(MiuixIcons.Play, "Build")
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
            TabRow(
                tabs = listOf("Files", "Editor", "Build"),
                selectedTabIndex = workspace.page,
                onTabSelected = {
                    if (it != Workspace.PAGE_EDITOR) {
                        focus.clearFocus()
                        workspace.saveAll()
                    }
                    workspace.page = it
                },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            )
            when (workspace.page) {
                Workspace.PAGE_FILES -> FilesPage(workspace)
                Workspace.PAGE_EDITOR -> EditorPage(workspace)
                else -> BuildPage(workspace, onInstall)
            }
        }
    }
}
