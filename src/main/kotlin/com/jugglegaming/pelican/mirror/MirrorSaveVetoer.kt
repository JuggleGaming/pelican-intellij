package com.jugglegaming.pelican.mirror

import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileDocumentSynchronizationVetoer
import com.jugglegaming.pelican.settings.PelicanSettings

class MirrorSaveVetoer : FileDocumentSynchronizationVetoer() {
    override fun maySaveDocument(document: Document, isSaveExplicit: Boolean): Boolean {
        if (isSaveExplicit || !PelicanSettings.getInstance().explicitSaveOnly) return true
        val mirror = MirrorService.getInstance()
        if (mirror.isForcedSave(document)) return true
        val file = FileDocumentManager.getInstance().getFile(document) ?: return true
        return !mirror.isMirrored(file)
    }
}
