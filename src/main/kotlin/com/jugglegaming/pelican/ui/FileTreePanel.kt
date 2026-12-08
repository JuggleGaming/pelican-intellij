package com.jugglegaming.pelican.ui

import com.intellij.icons.AllIcons
import com.intellij.ide.CopyPasteManagerEx
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.application.EDT
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.SimpleToolWindowPanel
import com.intellij.platform.ide.progress.withBackgroundProgress
import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.LoadingNode
import com.intellij.ui.PopupHandler
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.TreeSpeedSearch
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.tree.TreeUtil
import com.jugglegaming.pelican.api.RemoteFile
import com.jugglegaming.pelican.api.RemotePaths
import com.jugglegaming.pelican.api.ServerSession
import com.jugglegaming.pelican.mirror.MirrorService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.io.File
import javax.swing.DropMode
import javax.swing.Icon
import javax.swing.JTree
import javax.swing.TransferHandler
import javax.swing.event.TreeExpansionEvent
import javax.swing.event.TreeWillExpandListener
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreePath
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes

class FileTreePanel(private val project: Project, private val session: ServerSession) :
    SimpleToolWindowPanel(true, true), Disposable {
    private class RemoteNode(val remotePath: String, val file: RemoteFile?) : DefaultMutableTreeNode() {
        val isDir: Boolean get() = file == null || !file.isFile
        val name: String get() = if (remotePath == "/") "/" else RemotePaths.name(remotePath)
        var loaded = false

        init {
            if (isDir) add(LoadingNode())
        }

        override fun isLeaf() = !isDir
    }

    private val cs = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val rootNode = RemoteNode("/", null)
    private val model = DefaultTreeModel(rootNode)
    private val tree = Tree(model)

    private fun treePath(node: RemoteNode) = TreePath(model.getPathToRoot(node))

    init {
        tree.isRootVisible = true
        tree.showsRootHandles = true
        tree.cellRenderer = object : ColoredTreeCellRenderer() {
            override fun customizeCellRenderer(tree: JTree, value: Any?, selected: Boolean, expanded: Boolean, leaf: Boolean, row: Int, hasFocus: Boolean) {
                val node = value as? RemoteNode ?: run { append(value.toString(), SimpleTextAttributes.GRAYED_ATTRIBUTES); return }
                if (node.isDir) {
                    icon = AllIcons.Nodes.Folder
                    append(if (node.remotePath == "/") session.info.name else node.name)
                } else {
                    icon = FileTypeManager.getInstance().getFileTypeByFileName(node.name).icon
                    append(node.name)
                    append("  " + formatBytes(node.file?.size ?: 0), SimpleTextAttributes.GRAYED_ATTRIBUTES)
                }
                if (node.file?.isSymlink == true) append("  ↪", SimpleTextAttributes.GRAYED_ATTRIBUTES)
            }
        }
        TreeSpeedSearch.installOn(tree, false) { (it.lastPathComponent as? RemoteNode)?.name ?: "" }
        tree.addTreeWillExpandListener(object : TreeWillExpandListener {
            override fun treeWillExpand(event: TreeExpansionEvent) {
                val node = event.path.lastPathComponent as? RemoteNode ?: return
                if (!node.loaded) cs.launch { load(node) }
            }

            override fun treeWillCollapse(event: TreeExpansionEvent) = Unit
        })
        tree.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (e.clickCount == 2 && e.button == MouseEvent.BUTTON1) openSelected()
            }
        })
        tree.addKeyListener(object : KeyAdapter() {
            override fun keyPressed(e: KeyEvent) {
                when (e.keyCode) {
                    KeyEvent.VK_ENTER -> openSelected()
                    KeyEvent.VK_DELETE, KeyEvent.VK_BACK_SPACE -> deleteSelected()
                }
            }
        })
        installDropTarget()

        val popup = DefaultActionGroup(
            action("Open", AllIcons.Actions.MenuOpen) { openSelected() },
            action("Refresh", AllIcons.Actions.Refresh) { refreshSelected() },
            Separator.getInstance(),
            action("New File…", AllIcons.Actions.AddFile) { createFile() },
            action("New Folder…", AllIcons.Actions.NewFolder) { createFolder() },
            action("Rename…", null) { renameSelected() },
            action("Delete", AllIcons.Actions.GC) { deleteSelected() },
            Separator.getInstance(),
            action("Upload…", AllIcons.Actions.Upload) { uploadChosen() },
            action("Download To…", AllIcons.Actions.Download) { downloadSelected() },
            action("Copy Path", AllIcons.Actions.Copy) { copyPath() },
        )
        PopupHandler.installPopupMenu(tree, popup, "PelicanFiles")

        val toolbarGroup = DefaultActionGroup(
            action("Refresh", AllIcons.Actions.Refresh) { refreshSelected() },
            action("Upload…", AllIcons.Actions.Upload) { uploadChosen() },
            action("New Folder…", AllIcons.Actions.NewFolder) { createFolder() },
            action("Collapse All", AllIcons.Actions.Collapseall) { TreeUtil.collapseAll(tree, 0) },
        )
        val toolbar = ActionManager.getInstance().createActionToolbar("PelicanFilesToolbar", toolbarGroup, true)
        toolbar.targetComponent = tree
        setToolbar(toolbar.component)
        setContent(ScrollPaneFactory.createScrollPane(tree, true))

        cs.launch { load(rootNode) }
    }

    fun navigateTo(remotePath: String, isFile: Boolean) {
        cs.launch {
            var node = rootNode
            val parts = RemotePaths.normalize(remotePath).split('/').filter { it.isNotEmpty() }
            for (part in parts) {
                if (!node.loaded) load(node)
                val child = withContext(Dispatchers.EDT) {
                    node.children().toList().filterIsInstance<RemoteNode>().firstOrNull { it.name == part }
                } ?: break
                node = child
            }
            val target = node
            withContext(Dispatchers.EDT) {
                val path = treePath(target)
                if (target.isDir) tree.expandPath(path) else tree.expandPath(path.parentPath)
                tree.selectionPath = path
                tree.scrollPathToVisible(path)
            }
            if (isFile && !target.isDir) MirrorService.getInstance().open(project, session, target.remotePath)
        }
    }

    private suspend fun load(node: RemoteNode) {
        val files = try {
            withContext(Dispatchers.IO) { session.client.listFiles(session.uuid, node.remotePath) }
        } catch (e: Exception) {
            MirrorService.notify(project, "Could not load folder ${node.remotePath}: ${e.message}", NotificationType.ERROR)
            return
        }
        withContext(Dispatchers.EDT) {
            val expanded = TreeUtil.collectExpandedPaths(tree, treePath(node))
                .map { p -> (p.lastPathComponent as? RemoteNode)?.remotePath }
            val selected = (tree.selectionPath?.lastPathComponent as? RemoteNode)?.remotePath
            node.removeAllChildren()
            files.forEach { node.add(RemoteNode(RemotePaths.join(node.remotePath, it.name), it)) }
            node.loaded = true
            model.nodeStructureChanged(node)
            TreeUtil.treeNodeTraverser(node).filter(RemoteNode::class.java)
                .filter { it !== node && it.remotePath in expanded }
                .forEach { tree.expandPath(treePath(it)) }
            if (node === rootNode) tree.expandPath(treePath(rootNode))
            TreeUtil.treeNodeTraverser(node).filter(RemoteNode::class.java).firstOrNull { it.remotePath == selected }
                ?.let { tree.selectionPath = treePath(it) }
        }
    }

    private fun selectedNodes(): List<RemoteNode> = tree.selectionPaths.orEmpty().mapNotNull { it.lastPathComponent as? RemoteNode }

    private fun selectedNode(): RemoteNode? = tree.selectionPath?.lastPathComponent as? RemoteNode

    private fun targetDir(): RemoteNode {
        val node = selectedNode() ?: return rootNode
        return if (node.isDir) node else node.parent as? RemoteNode ?: rootNode
    }

    private fun openSelected() {
        val node = selectedNode() ?: return
        if (node.isDir) {
            val path = treePath(node)
            if (tree.isExpanded(path)) tree.collapsePath(path) else tree.expandPath(path)
        } else {
            cs.launch { MirrorService.getInstance().open(project, session, node.remotePath) }
        }
    }

    private fun refreshSelected() {
        val dir = targetDir()
        cs.launch { load(dir) }
    }

    private fun createFile() {
        val dir = targetDir()
        val name = Messages.showInputDialog(project, "File name in ${dir.remotePath}:", "New File", null)?.trim()
        if (name.isNullOrEmpty() || name.contains('/')) return
        val path = RemotePaths.join(dir.remotePath, name)
        runRemote("Creating file $path") {
            session.client.write(session.uuid, path, ByteArray(0))
            load(dir)
            MirrorService.getInstance().open(project, session, path)
        }
    }

    private fun createFolder() {
        val dir = targetDir()
        val name = Messages.showInputDialog(project, "Folder name in ${dir.remotePath}:", "New Folder", null)?.trim()
        if (name.isNullOrEmpty() || name.contains('/')) return
        runRemote("Creating folder") {
            session.client.createFolder(session.uuid, dir.remotePath, name)
            load(dir)
        }
    }

    private fun renameSelected() {
        val node = selectedNode()?.takeIf { it !== rootNode } ?: return
        val parent = node.parent as? RemoteNode ?: return
        val newName = Messages.showInputDialog(project, "New name:", "Rename", null, node.name, null)?.trim()
        if (newName.isNullOrEmpty() || newName == node.name || newName.contains('/')) return
        runRemote("Rename") {
            session.client.rename(session.uuid, parent.remotePath, node.name, newName)
            load(parent)
        }
    }

    private fun deleteSelected() {
        val nodes = selectedNodes().filter { it !== rootNode }
        if (nodes.isEmpty()) return
        val label = if (nodes.size == 1) nodes[0].remotePath else "${nodes.size} items"
        if (Messages.showYesNoDialog(project, "Delete $label from the server?", "Delete", Messages.getWarningIcon()) != Messages.YES) return
        runRemote("Delete") {
            nodes.groupBy { it.parent as RemoteNode }.forEach { (parent, children) ->
                session.client.delete(session.uuid, parent.remotePath, children.map { it.name })
                load(parent)
            }
        }
    }

    private fun uploadChosen() {
        val dir = targetDir()
        val descriptor = FileChooserDescriptorFactory.createAllButJarContentsDescriptor().withTitle("Upload Files to ${dir.remotePath}")
        val files = FileChooser.chooseFiles(descriptor, project, null).mapNotNull { runCatching { it.toNioPath().toFile() }.getOrNull() }
        if (files.isNotEmpty()) upload(dir, files)
    }

    private fun upload(dir: RemoteNode, files: List<File>) {
        cs.launch {
            withBackgroundProgress(project, "Uploading ${files.size} file(s) to ${dir.remotePath}") {
                try {
                    withContext(Dispatchers.IO) { files.forEach { uploadRecursive(dir.remotePath, it) } }
                    MirrorService.notify(project, "Uploaded ${files.size} file(s) to ${dir.remotePath}")
                } catch (e: Exception) {
                    MirrorService.notify(project, "Upload failed: ${e.message}", NotificationType.ERROR)
                }
            }
            load(dir)
        }
    }

    private fun uploadRecursive(remoteDir: String, file: File) {
        if (file.isDirectory) {
            runCatching { session.client.createFolder(session.uuid, remoteDir, file.name) }
            val sub = RemotePaths.join(remoteDir, file.name)
            file.listFiles()?.forEach { uploadRecursive(sub, it) }
        } else {
            session.client.upload(session.uuid, remoteDir, file.name, file.toPath().readBytes())
        }
    }

    private fun downloadSelected() {
        val files = selectedNodes().filter { !it.isDir }
        if (files.isEmpty()) return
        val target = FileChooser.chooseFile(
            FileChooserDescriptorFactory.createSingleFolderDescriptor().withTitle("Choose Target Folder"), project, null,
        )?.toNioPath() ?: return
        runRemote("Download") {
            files.forEach { target.resolve(it.name).writeBytes(session.client.download(session.uuid, it.remotePath)) }
            MirrorService.notify(project, "Downloaded ${files.size} file(s) to $target")
        }
    }

    private fun copyPath() {
        val node = selectedNode() ?: return
        CopyPasteManagerEx.getInstance().setContents(StringSelection(node.remotePath))
    }

    private fun installDropTarget() {
        tree.dropMode = DropMode.ON
        tree.transferHandler = object : TransferHandler() {
            override fun canImport(support: TransferSupport) = support.isDataFlavorSupported(DataFlavor.javaFileListFlavor)

            override fun importData(support: TransferSupport): Boolean {
                if (!canImport(support)) return false
                @Suppress("UNCHECKED_CAST")
                val files = runCatching { support.transferable.getTransferData(DataFlavor.javaFileListFlavor) as List<File> }.getOrNull()
                    ?: return false
                val dropPath = (support.dropLocation as? JTree.DropLocation)?.path
                val node = dropPath?.lastPathComponent as? RemoteNode
                val dir = when {
                    node == null -> rootNode
                    node.isDir -> node
                    else -> node.parent as? RemoteNode ?: rootNode
                }
                upload(dir, files)
                return true
            }
        }
    }

    private fun runRemote(what: String, block: suspend () -> Unit) {
        cs.launch {
            try {
                withContext(Dispatchers.IO) { block() }
            } catch (e: Exception) {
                MirrorService.notify(project, "$what failed: ${e.message}", NotificationType.ERROR)
            }
        }
    }

    private fun action(text: String, icon: Icon?, run: () -> Unit): AnAction =
        object : DumbAwareAction(text, null, icon) {
            override fun actionPerformed(e: AnActionEvent) = run()
            override fun getActionUpdateThread() = ActionUpdateThread.EDT
        }

    override fun dispose() {
        cs.cancel()
    }

    companion object {
        fun formatBytes(bytes: Long): String = when {
            bytes >= 1L shl 30 -> "%.1f GB".format(bytes / (1L shl 30).toDouble())
            bytes >= 1L shl 20 -> "%.1f MB".format(bytes / (1L shl 20).toDouble())
            bytes >= 1L shl 10 -> "%.0f KB".format(bytes / (1L shl 10).toDouble())
            else -> "$bytes B"
        }
    }
}
