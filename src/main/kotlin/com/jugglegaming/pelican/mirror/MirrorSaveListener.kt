package com.jugglegaming.pelican.mirror

import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent

class MirrorSaveListener : BulkFileListener {
    override fun after(events: List<VFileEvent>) {
        val mirror = MirrorService.getInstance()
        for (event in events) {
            if (event !is VFileContentChangeEvent || event.isFromRefresh) continue
            if (mirror.isMirrored(event.file)) mirror.upload(event.file)
        }
    }
}
