package pro.pixelx.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.preference.SwitchPreference
import java.io.File

@Composable
fun BuildPage(workspace: Workspace, onInstall: (File) -> Unit) {
    val list = rememberLazyListState()
    LaunchedEffect(workspace.log.size) {
        if (workspace.log.isNotEmpty()) list.scrollToItem(workspace.log.lastIndex)
    }

    Column(
        Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Card(Modifier.fillMaxWidth()) {
            SwitchPreference(
                title = "AndroidX (AppCompat)",
                checked = workspace.androidx,
                onCheckedChange = { workspace.toggleAndroidx(it) },
                enabled = !workspace.building,
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TextButton(
                if (workspace.building) "Cancel" else "Build APK",
                { if (workspace.building) workspace.cancel() else workspace.build() },
                Modifier.weight(1f),
                colors = ButtonDefaults.textButtonColorsPrimary(),
            )
            TextButton(
                "Install",
                { workspace.apk?.let(onInstall) },
                Modifier.weight(1f),
                enabled = workspace.apk != null && !workspace.building,
            )
        }
        Card(Modifier.fillMaxWidth().weight(1f)) {
            SelectionContainer {
                LazyColumn(Modifier.fillMaxSize().padding(10.dp), state = list) {
                    items(workspace.log) { line ->
                        Text(line, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                    }
                }
            }
        }
    }
}
