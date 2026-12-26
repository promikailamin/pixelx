package pro.pixelx

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import pro.pixelx.ui.HomeScreen
import pro.pixelx.ui.ProjectScreen
import pro.pixelx.ui.Workspace
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController
import java.io.File

class MainActivity : ComponentActivity() {
    private var workspace by mutableStateOf<Workspace?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val root = File(filesDir, "projects").apply { mkdirs() }
        savedInstanceState?.getString(OPEN_PROJECT)
            ?.let { File(root, it) }
            ?.takeIf { it.isDirectory }
            ?.let { open(it) }

        setContent {
            val theme = remember { ThemeController(ColorSchemeMode.System) }
            MiuixTheme(controller = theme) {
                val current = workspace
                if (current == null) HomeScreen(root, ::open)
                else ProjectScreen(current, onClose = ::close, onInstall = ::install)
            }
        }
    }

    private fun open(project: File) {
        workspace = Workspace(applicationContext, project)
    }

    private fun close() {
        workspace?.close()
        workspace = null
    }

    override fun onResume() {
        super.onResume()
        workspace?.reloadFromDisk()
    }

    override fun onPause() {
        workspace?.saveAll()
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        workspace?.let { outState.putString(OPEN_PROJECT, it.project.name) }
    }

    override fun onDestroy() {
        workspace?.close()
        super.onDestroy()
    }

    private fun install(apk: File) {
        if (!packageManager.canRequestPackageInstalls()) {
            Toast.makeText(this, "Allow \"install unknown apps\", then tap Install again.", Toast.LENGTH_LONG).show()
            startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
            )
            return
        }
        val uri = FileProvider.getUriForFile(this, "pro.pixelx.files", apk)
        startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    private companion object {
        const val OPEN_PROJECT = "open_project"
    }
}
