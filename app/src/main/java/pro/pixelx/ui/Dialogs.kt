package pro.pixelx.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.window.WindowDialog

@Composable
fun DialogButtons(confirm: String, onDismiss: () -> Unit, onConfirm: () -> Unit, enabled: Boolean = true) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton("Cancel", onDismiss, Modifier.weight(1f))
        TextButton(
            confirm,
            onConfirm,
            Modifier.weight(1f),
            enabled = enabled,
            colors = ButtonDefaults.textButtonColorsPrimary(),
        )
    }
}

@Composable
fun NameDialog(title: String, initial: String, confirm: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    val name = rememberTextFieldState(initial)
    WindowDialog(show = true, title = title, onDismissRequest = onDismiss) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TextField(state = name, modifier = Modifier.fillMaxWidth(), label = "Name")
            DialogButtons(confirm, onDismiss, { onConfirm(name.text.toString().trim()) })
        }
    }
}

@Composable
fun ConfirmDialog(title: String, summary: String, confirm: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    WindowDialog(show = true, title = title, summary = summary, onDismissRequest = onDismiss) {
        DialogButtons(confirm, onDismiss, onConfirm)
    }
}
