package com.jugglegaming.pelican.mirror

import com.intellij.diff.DiffContentFactory
import com.intellij.diff.DiffDialogHints
import com.intellij.diff.DiffManager
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.WindowManager
import com.jugglegaming.pelican.api.PelicanApiException
import com.jugglegaming.pelican.api.PelicanClient
import com.jugglegaming.pelican.api.PelicanSessions
import com.jugglegaming.pelican.api.RemotePaths
import com.jugglegaming.pelican.api.ServerSession
import com.jugglegaming.pelican.settings.PanelStore
import com.jugglegaming.pelican.settings.PelicanSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.writeBytes

@Service(Service.Level.APP)
class MirrorService(private val scope: CoroutineScope) : Disposable {
    val root: Path = Path.of(PathManager.getSystemPath(), "pelican-open")

    private val pendingUploads = ConcurrentHashMap<Path, Job>()
    private val serverHashes = ConcurrentHashMap<Path, String>()

    @Volatile private var forcedSave: Document? = null

    data class Target(val panelUrl: String, val serverUuid: String, val remotePath: String)

    fun isMirrored(file: VirtualFile): Boolean = file.isInLocalFileSystem && file.path.startsWith(root.toString())

    fun isForcedSave(document: Document): Boolean = forcedSave === document

    fun serverRoot(panelUrl: String, uuid: String): Path = root.resolve(panelKey(panelUrl)).resolve(uuid)

    fun localPath(panelUrl: String, uuid: String, remotePath: String): Path {
        val relative = RemotePaths.normalize(remotePath).removePrefix("/")
        val serverRoot = serverRoot(panelUrl, uuid)
        val path = if (relative.isEmpty()) serverRoot else serverRoot.resolve(relative).normalize()
        require(path.startsWith(serverRoot)) { "Path outside the server: $remotePath" }
        return path
    }

    fun targetOf(file: VirtualFile): Target? {
        val path = nioPath(file) ?: return null
        if (!path.startsWith(root)) return null
        val relative = root.relativize(path)
        if (relative.nameCount < 3) return null
        val panelHash = relative.getName(0).toString()
        val uuid = relative.getName(1).toString()
        val panelUrl = PanelStore.getInstance().panels.firstOrNull { panelKey(it.url) == panelHash }?.url ?: return null
        val remote = "/" + relative.subpath(2, relative.nameCount).joinToString("/")
        return Target(panelUrl, uuid, remote)
    }

    suspend fun open(project: Project, session: ServerSession, remotePath: String) {
        val local = localPath(session.panelUrl, session.uuid, remotePath)
        val existing = LocalFileSystem.getInstance().findFileByNioFile(local)
        val hasUnsavedChanges = existing != null && withContext(Dispatchers.EDT) {
            FileDocumentManager.getInstance().let { fdm -> fdm.getCachedDocument(existing)?.let(fdm::isDocumentUnsaved) == true }
        }
        if (!hasUnsavedChanges) {
            pendingUploads[local]?.join()
            try {
                val bytes = withContext(Dispatchers.IO) { session.client.download(session.uuid, remotePath) }
                withContext(Dispatchers.IO) {
                    local.parent.createDirectories()
                    local.writeBytes(bytes)
                }
                serverHashes[local] = sha256(bytes)
            } catch (e: Exception) {
                notify(project, "Could not load $remotePath: ${e.message}", NotificationType.ERROR)
                if (!local.exists()) return
            }
        }
        val vFile = withContext(Dispatchers.IO) {
            LocalFileSystem.getInstance().refreshAndFindFileByNioFile(local)?.also { it.refresh(false, false) }
        } ?: return
        withContext(Dispatchers.EDT) {
            OpenFileDescriptor(project, vFile).navigate(true)
        }
    }

    fun upload(file: VirtualFile) {
        val target = targetOf(file) ?: return
        val key = nioPath(file) ?: return
        val previous = pendingUploads[key]
        val job = scope.launch(Dispatchers.IO) {
            previous?.join()
            val project = findProjectFor(file)
            try {
                val client = PanelStore.getInstance().client(target.panelUrl)
                    ?: error("Not signed in to ${target.panelUrl}")
                val content = file.contentsToByteArray()
                val onServer = downloadOrNull(client, target)
                val known = serverHashes[key]
                if (onServer != null && known != null) {
                    val serverHash = sha256(onServer)
                    if (serverHash != known && serverHash != sha256(content) &&
                        !resolveConflict(project, file, target, key, onServer)
                    ) {
                        return@launch
                    }
                }
                client.write(target.serverUuid, target.remotePath, content)
                serverHashes[key] = sha256(content)
                withContext(Dispatchers.EDT) {
                    project?.let { WindowManager.getInstance().getStatusBar(it)?.info = "Pelican: uploaded ${target.remotePath}" }
                }
            } catch (e: Exception) {
                notify(project, "Uploading ${target.remotePath} failed: ${e.message}", NotificationType.ERROR)
            }
        }
        pendingUploads[key] = job
        job.invokeOnCompletion { pendingUploads.remove(key, job) }
    }

    fun prepareServerClose(project: Project, panelUrl: String, uuid: String): Boolean {
        val fdm = FileDocumentManager.getInstance()
        val dir = serverRoot(panelUrl, uuid)
        val unsaved = fdm.unsavedDocuments.filter { doc -> fdm.getFile(doc)?.let { isUnder(it, dir) } == true }
        if (unsaved.isEmpty()) return true
        if (!PelicanSettings.getInstance().explicitSaveOnly) {
            unsaved.forEach(::saveNow)
            return true
        }
        val names = unsaved.mapNotNull { fdm.getFile(it)?.let(::targetOf)?.remotePath }.joinToString("\n")
        val choice = Messages.showDialog(
            project,
            "These server files have unsaved changes:\n\n$names\n\nClosing the server deletes the local copies.",
            "Close Server",
            arrayOf("Upload", "Discard", "Cancel"),
            0,
            Messages.getWarningIcon(),
        )
        when (choice) {
            0 -> unsaved.forEach(::saveNow)
            1 -> unsaved.forEach(fdm::reloadFromDisk)
            else -> return false
        }
        return true
    }

    fun releaseServer(panelUrl: String, uuid: String) {
        val dir = serverRoot(panelUrl, uuid)
        val projects = ProjectManager.getInstance().openProjects.filter { !it.isDisposed }
        val key = ServerSession.keyOf(panelUrl, uuid)
        if (projects.any { PelicanSessions.getInstance(it).isOpen(key) }) return
        if (projects.any { p -> p.basePath?.let { Path.of(it).normalize().startsWith(dir) } == true }) return

        projects.forEach { p ->
            val editors = FileEditorManager.getInstance(p)
            editors.openFiles.filter { isUnder(it, dir) }.forEach(editors::closeFile)
        }
        scope.launch(Dispatchers.IO) {
            pendingUploads.filterKeys { it.startsWith(dir) }.values.forEach { it.join() }
            serverHashes.keys.removeIf { it.startsWith(dir) }
            dir.toFile().deleteRecursively()
            LocalFileSystem.getInstance().refreshNioFiles(listOf(dir))
        }
    }

    override fun dispose() {
        root.toFile().deleteRecursively()
    }

    private fun saveNow(document: Document) {
        forcedSave = document
        try {
            FileDocumentManager.getInstance().saveDocument(document)
        } finally {
            forcedSave = null
        }
    }

    private suspend fun resolveConflict(project: Project?, file: VirtualFile, target: Target, key: Path, onServer: ByteArray): Boolean =
        withContext(Dispatchers.EDT) {
            val choice = Messages.showDialog(
                project,
                "${target.remotePath} was changed on the server since you opened it.\n\n" +
                    "Overwrite it with your version?",
                "Pelican: File Changed on Server",
                arrayOf("Overwrite", "Compare…", "Cancel"),
                1,
                Messages.getWarningIcon(),
            )
            when (choice) {
                0 -> true
                1 -> {
                    showDiff(project, file, target, onServer)
                    serverHashes[key] = sha256(onServer)
                    val upload = Messages.showYesNoDialog(
                        project,
                        "Upload your version of ${target.remotePath} now?",
                        "Pelican",
                        "Upload",
                        "Don't Upload",
                        Messages.getQuestionIcon(),
                    ) == Messages.YES
                    val fdm = FileDocumentManager.getInstance()
                    val document = fdm.getCachedDocument(file)
                    when {
                        !upload -> {
                            notify(project, "${target.remotePath} was not uploaded.", NotificationType.WARNING)
                            false
                        }
                        document != null && fdm.isDocumentUnsaved(document) -> {
                            saveNow(document)
                            false
                        }
                        else -> true
                    }
                }
                else -> {
                    notify(project, "${target.remotePath} was not uploaded; your version is only saved locally.", NotificationType.WARNING)
                    false
                }
            }
        }

    private fun showDiff(project: Project?, file: VirtualFile, target: Target, onServer: ByteArray) {
        val contents = DiffContentFactory.getInstance()
        val request = SimpleDiffRequest(
            target.remotePath,
            contents.create(project, String(onServer, file.charset), file.fileType),
            contents.create(project, file),
            "On the server",
            "Your version",
        )
        DiffManager.getInstance().showDiff(project, request, DiffDialogHints.MODAL)
    }

    private fun downloadOrNull(client: PelicanClient, target: Target): ByteArray? =
        try {
            client.download(target.serverUuid, target.remotePath)
        } catch (e: PelicanApiException) {
            if (e.status != 404) throw e
            null
        }

    private fun isUnder(file: VirtualFile, dir: Path): Boolean = nioPath(file)?.startsWith(dir) == true

    private fun nioPath(file: VirtualFile): Path? = runCatching { file.toNioPath().normalize() }.getOrNull()

    private fun findProjectFor(file: VirtualFile): Project? =
        ProjectManager.getInstance().openProjects
            .firstOrNull { !it.isDisposed && FileEditorManager.getInstance(it).isFileOpen(file) }

    companion object {
        fun getInstance(): MirrorService = service()

        fun panelKey(panelUrl: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(PelicanClient.normalizePanelUrl(panelUrl).toByteArray())
            return digest.take(6).joinToString("") { "%02x".format(it) }
        }

        fun notify(project: Project?, message: String, type: NotificationType = NotificationType.INFORMATION) {
            NotificationGroupManager.getInstance().getNotificationGroup("Pelican")
                .createNotification(message, type)
                .notify(project)
        }

        private fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
