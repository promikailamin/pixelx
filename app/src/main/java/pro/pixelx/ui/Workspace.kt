package pro.pixelx.ui

import android.content.Context
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import codeformatter.CodeFormatter
import pro.pixelx.Builder
import pro.pixelx.editor.CodeView
import pro.pixelx.pipeline.BuildException
import pro.pixelx.project.Projects
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets

/** One file open in the editor. It keeps its own view, so cursor and undo survive tab switches. */
class OpenFile(val file: File, val view: CodeView, var eol: String, var stamp: Long)

/** Everything about the project that is currently open. */
class Workspace(private val context: Context, val project: File) : Builder.Listener {
    val tabs = mutableStateListOf<OpenFile>()
    var active by mutableStateOf<OpenFile?>(null)

    /** Bumped on every editor change, so the status bar and tab titles redraw. */
    var editorRevision by mutableIntStateOf(0)
        private set

    /** Bumped when files are created, renamed or deleted, so the tree redraws. */
    var treeRevision by mutableIntStateOf(0)

    var page by mutableIntStateOf(PAGE_FILES)
    val log = mutableStateListOf<String>()
    var building by mutableStateOf(false)
        private set
    var apk by mutableStateOf<File?>(null)
        private set
    var androidx by mutableStateOf(Projects.usesAndroidx(project))
        private set

    private var builder: Builder? = null

    init {
        // Reconnect to a build of this project that is running or finished earlier.
        if (Builder.latest_project() == project.absolutePath) {
            builder = Builder(context, project.absolutePath).setListener(this)
            building = builder?.is_running() == true
        }
    }

    // ---- files ----

    /** The view is created by the caller because it needs the Activity context. */
    fun open(file: File, newView: () -> CodeView) {
        tabs.firstOrNull { it.file == file }?.let {
            active = it
            page = PAGE_EDITOR
            return
        }
        try {
            val (text, eol) = read(file)
            val view = newView()
            view.setWorkDir(File(project, "java").absolutePath)
            view.load(text, language(file))
            view.setFile(file.absolutePath)
            view.listener = CodeView.Listener { editorRevision++ }
            val tab = OpenFile(file, view, eol, file.lastModified())
            tabs.add(tab)
            active = tab
            page = PAGE_EDITOR
        } catch (e: IOException) {
            toast("Can't open ${file.name}: ${e.message ?: "not a UTF-8 text file"}")
        }
    }

    fun save(tab: OpenFile): Boolean {
        if (!tab.view.modified) return true
        return try {
            tab.file.writeText(tab.view.text.replace("\n", tab.eol))
            tab.stamp = tab.file.lastModified()
            tab.view.modified = false
            tab.view.rescan()
            editorRevision++
            true
        } catch (e: IOException) {
            toast("Could not save ${tab.file.name}: ${e.message}")
            false
        }
    }

    fun saveAll(): Boolean = tabs.toList().map { save(it) }.all { it }

    fun closeTab(tab: OpenFile) {
        if (!save(tab)) return
        val index = tabs.indexOf(tab)
        tabs.remove(tab)
        if (active == tab) active = tabs.getOrNull(index.coerceAtMost(tabs.lastIndex))
    }

    /** Closes the tabs of a file, or of everything below a folder. */
    fun closeUnder(path: File) {
        tabs.filter { it.file == path || it.file.path.startsWith(path.path + File.separator) }
            .forEach { closeTab(it) }
    }

    /** Picks up edits made with a file manager while the app was away. */
    fun reloadFromDisk() {
        tabs.toList().forEach { tab ->
            if (!tab.file.isFile) {
                tabs.remove(tab)
                if (active == tab) active = tabs.firstOrNull()
            } else if (!tab.view.modified && tab.file.lastModified() != tab.stamp) {
                try {
                    val (text, eol) = read(tab.file)
                    tab.view.load(text, language(tab.file))
                    tab.view.setFile(tab.file.absolutePath)
                    tab.eol = eol
                    tab.stamp = tab.file.lastModified()
                } catch (e: IOException) {
                    toast("Could not reload ${tab.file.name}")
                }
            }
        }
        treeRevision++
    }

    fun format() {
        val tab = active ?: return
        val language = when (tab.file.extension.lowercase()) {
            "java" -> CodeFormatter.Language.JAVA
            "kt", "kts" -> CodeFormatter.Language.KOTLIN
            "xml" -> CodeFormatter.Language.XML
            else -> return toast("The formatter handles Java, Kotlin and XML")
        }
        val before = tab.view.text
        val cursor = tab.view.cursorOffset()
        // Off the main thread: large files take a noticeable moment.
        Thread {
            val result = CodeFormatter.formatWithSelection(before, cursor, cursor, language)
            tab.view.post {
                if (tab.view.text == before && result.text != before) {
                    tab.view.replaceAll(result.text, result.cursor)
                }
            }
        }.start()
    }

    private fun read(file: File): Pair<String, String> {
        if (file.length() > MAX_FILE) throw IOException("file is over 1 MB")
        // Strict decode: refuse other encodings instead of damaging them on save.
        val text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(file.readBytes())).toString()
        val eol = if (text.contains("\r\n")) "\r\n" else "\n"
        return text.replace("\r\n", "\n") to eol
    }

    private fun language(file: File) = when (file.extension.lowercase()) {
        "kt", "kts" -> 1
        "json" -> 2
        "xml" -> 3
        else -> 0
    }

    // ---- build ----

    fun toggleAndroidx(on: Boolean) {
        try {
            tabs.firstOrNull { it.file == File(project, "config.json") }?.let { save(it) }
            Projects.setUsesAndroidx(project, on)
            androidx = on
            reloadFromDisk()
        } catch (e: IOException) {
            toast("Could not update config.json: ${e.message}")
        }
    }

    fun build() {
        page = PAGE_BUILD
        if (!saveAll()) return
        if (Builder.is_busy()) return on_build_refused()
        androidx = Projects.usesAndroidx(project)
        builder?.setListener(null)
        log.clear()
        apk = null
        building = true
        builder = Builder(context, project.absolutePath).build(androidx).setListener(this)
    }

    fun cancel() {
        builder?.cancel()
    }

    fun close() {
        saveAll()
        builder?.setListener(null)
    }

    override fun on_update(message: String) {
        log.add(message)
    }

    override fun on_build_complete(apk: File) {
        this.apk = apk
        building = false
    }

    override fun on_build_cancel() {
        log.add("\nBUILD CANCELLED")
        building = false
    }

    override fun on_build_failed(reason: String, error: Throwable) {
        Log.e("PixelX", "Build failed", error)
        log.add("\nBUILD FAILED: $reason")
        if (error !is BuildException) log.add(Log.getStackTraceString(error))
        building = false
    }

    override fun on_build_refused() {
        log.add("Can't start: a build is already running.")
    }

    private fun toast(message: String) = Toast.makeText(context, message, Toast.LENGTH_LONG).show()

    companion object {
        const val PAGE_FILES = 0
        const val PAGE_EDITOR = 1
        const val PAGE_BUILD = 2
        private const val MAX_FILE = 1_000_000L
    }
}
