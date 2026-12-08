package com.jugglegaming.pelican.mirror

import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.vfs.VirtualFile
import com.jugglegaming.pelican.settings.PelicanSettings

class MirrorCloseListener : FileEditorManagerListener {
    override fun fileClosed(source: FileEditorManager, file: VirtualFile) {
        if (!MirrorService.getInstance().isMirrored(file)) return
        val stillOpen = ProjectManager.getInstance().openProjects
            .any { !it.isDisposed && FileEditorManager.getInstance(it).isFileOpen(file) }
        if (stillOpen) return

        val fdm = FileDocumentManager.getInstance()
        val document = fdm.getCachedDocument(file) ?: return
        if (!fdm.isDocumentUnsaved(document)) return

        if (PelicanSettings.getInstance().explicitSaveOnly) {
            fdm.reloadFromDisk(document)
        } else {
            fdm.saveDocument(document)
        }
    }
}
