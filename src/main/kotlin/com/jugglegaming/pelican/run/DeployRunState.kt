package com.jugglegaming.pelican.run

import com.intellij.execution.DefaultExecutionResult
import com.intellij.execution.ExecutionResult
import com.intellij.execution.Executor
import com.intellij.execution.configurations.RunProfileState
import com.intellij.execution.filters.TextConsoleBuilderFactory
import com.intellij.execution.process.AnsiEscapeDecoder
import com.intellij.execution.process.ProcessHandler
import com.intellij.execution.process.ProcessOutputTypes
import com.intellij.execution.runners.ProgramRunner
import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.jugglegaming.pelican.api.ConsoleSocket
import com.jugglegaming.pelican.api.PelicanSessions
import com.jugglegaming.pelican.api.RemotePaths
import com.jugglegaming.pelican.api.ServerStats
import com.jugglegaming.pelican.ui.FileTreePanel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.OutputStream
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.readBytes

class DeployRunState(private val project: Project, private val options: DeployOptions) : RunProfileState {
    override fun execute(executor: Executor, runner: ProgramRunner<*>): ExecutionResult {
        val console = TextConsoleBuilderFactory.getInstance().createBuilder(project).apply { setViewer(true) }.console
        val handler = DeployProcessHandler(project, options)
        console.attachToProcess(handler)
        return DefaultExecutionResult(console, handler)
    }
}

class DeployProcessHandler(private val project: Project, private val options: DeployOptions) : ProcessHandler() {
    private val ansi = AnsiEscapeDecoder()
    private val listenerScope: Disposable = Disposer.newDisposable("Pelican deploy console")
    private var job: Job? = null

    override fun startNotify() {
        super.startNotify()
        job = PelicanSessions.getInstance(project).scope.launch { run() }
    }

    private suspend fun run() {
        try {
            val sessions = PelicanSessions.getInstance(project)
            val panelUrl = options.panelUrl ?: error("No server selected")
            val uuid = options.serverUuid ?: error("No server selected")
            val session = sessions.open(panelUrl, uuid)

            val local = withContext(Dispatchers.IO) { resolveLocalFile() }
            val remoteDir = RemotePaths.normalize(options.remoteDir)
            val remoteName = options.remoteName?.takeIf { it.isNotBlank() } ?: local.name
            val bytes = withContext(Dispatchers.IO) { local.readBytes() }

            system("Uploading ${local.name} (${FileTreePanel.formatBytes(bytes.size.toLong())}) to ${session.info.name}:${RemotePaths.join(remoteDir, remoteName)}…")
            withContext(Dispatchers.IO) { session.client.upload(uuid, remoteDir, remoteName, bytes) }
            system("Uploaded.")

            if (options.attachConsole) {
                session.addListener(object : ConsoleSocket.Listener {
                    override fun onConsole(line: String) = out(line + "\n", ProcessOutputTypes.STDOUT)
                    override fun onSystem(message: String) = system(message)
                    override fun onState(state: String) = system("Status: $state")
                    override fun onStats(stats: ServerStats) = Unit
                    override fun onConnected(connected: Boolean) = Unit
                }, listenerScope)
            }

            when (runCatching { AfterUpload.valueOf(options.afterUpload ?: "") }.getOrDefault(AfterUpload.RESTART)) {
                AfterUpload.RESTART -> {
                    withContext(Dispatchers.IO) { session.client.power(uuid, "restart") }
                    system("Restart triggered.")
                }
                AfterUpload.COMMAND -> {
                    val command = options.command.orEmpty()
                    withContext(Dispatchers.IO) { session.client.command(uuid, command) }
                    system("Command sent: $command")
                }
                AfterUpload.NOTHING -> Unit
            }

            if (options.attachConsole) {
                system("Following the server console. Stop only detaches this view, the server keeps running.\n")
            } else {
                finish(0)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            out("Deploy failed: ${e.message}\n", ProcessOutputTypes.STDERR)
            finish(1)
        }
    }

    private fun resolveLocalFile(): Path {
        val raw = options.localFile?.trim().orEmpty()
        require(raw.isNotEmpty()) { "No local file specified" }
        val base = project.basePath?.let(Path::of) ?: Path.of(".")
        val path = base.resolve(raw).normalize()
        if (!path.name.contains('*') && !path.name.contains('?')) {
            require(path.isRegularFile()) { "File not found: $path (was it built?)" }
            return path
        }
        val matcher = FileSystems.getDefault().getPathMatcher("glob:" + path.name)
        val dir = path.parent
        require(Files.isDirectory(dir)) { "Folder not found: $dir (was it built?)" }
        return Files.list(dir).use { stream ->
            stream.filter { it.isRegularFile() && matcher.matches(it.fileName) }
                .filter { f -> listOf("-sources.jar", "-javadoc.jar", "-plain.jar").none { f.name.endsWith(it) } }
                .max(compareBy { it.getLastModifiedTime() })
                .orElseThrow { IllegalArgumentException("No file matches $raw in $dir") }
        }
    }

    private fun system(text: String) = notifyTextAvailable("[Pelican] $text\n", ProcessOutputTypes.SYSTEM)

    private fun out(text: String, type: Key<*>) {
        synchronized(ansi) {
            ansi.escapeText(text, type) { chunk, key -> notifyTextAvailable(chunk, key) }
        }
    }

    private fun finish(exitCode: Int) {
        Disposer.dispose(listenerScope)
        if (!isProcessTerminated && !isProcessTerminating) notifyProcessTerminated(exitCode)
    }

    override fun destroyProcessImpl() {
        job?.cancel()
        Disposer.dispose(listenerScope)
        notifyProcessTerminated(0)
    }

    override fun detachProcessImpl() {
        job?.cancel()
        Disposer.dispose(listenerScope)
        notifyProcessDetached()
    }

    override fun detachIsDefault() = false

    override fun getProcessInput(): OutputStream? = null
}
