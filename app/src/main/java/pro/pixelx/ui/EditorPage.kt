package pro.pixelx.ui

import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val SYMBOLS = listOf("{", "}", "(", ")", ";", ".", "=", "\"", "<", ">", "/", "[", "]", "+", "-", "!", "&", "|", ":", "@")

@Composable
fun ColumnScope.EditorPage(workspace: Workspace) {
    val tab = workspace.active
    if (tab == null) {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Text("Open a file from the Files tab")
        }
        return
    }
    val revision = workspace.editorRevision

    // Open files
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        workspace.tabs.forEach { open ->
            val selected = open == tab
            val dirty = revision >= 0 && open.view.modified
            Row(
                Modifier.clickable { workspace.active = open }
                    .background(if (selected) MiuixTheme.colorScheme.surfaceContainer else Color.Transparent)
                    .padding(start = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    (if (dirty) "● " else "") + open.file.name,
                    color = if (selected) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurface,
                    fontSize = 14.sp,
                    maxLines = 1,
                )
                Key("×") { workspace.closeTab(open) }
            }
        }
    }

    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        Key("Save") { workspace.save(tab) }
        Key("Undo") { tab.view.undo() }
        Key("Format") { workspace.format() }
        Key("Select all") { tab.view.selectAll() }
        Key("Copy") { tab.view.copy() }
        Key("Cut") { tab.view.cut() }
        Key("Paste") { tab.view.paste() }
    }

    // One container whose child is swapped, so each file keeps its own CodeView.
    AndroidView(
        factory = { FrameLayout(it) },
        modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds(),
        update = { container ->
            if (container.getChildAt(0) !== tab.view) {
                container.removeAllViews()
                (tab.view.parent as? ViewGroup)?.removeView(tab.view)
                container.addView(tab.view, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            }
        },
    )

    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
        Key("Tab") { tab.view.indent() }
        SYMBOLS.forEach { symbol -> Key(symbol) { tab.view.insert(symbol) } }
    }

    Text(
        if (revision >= 0) tab.view.position() else "",
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        fontSize = 12.sp,
        fontFamily = FontFamily.Monospace,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun Key(label: String, onClick: () -> Unit) {
    Text(
        label,
        Modifier.clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 12.dp),
        fontSize = 14.sp,
        color = MiuixTheme.colorScheme.primary,
    )
}
