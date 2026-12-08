package com.jugglegaming.pelican.mirror

import com.intellij.openapi.fileEditor.impl.NonProjectFileWritingAccessExtension
import com.intellij.openapi.vfs.VirtualFile

class MirrorWriteAccess : NonProjectFileWritingAccessExtension {
    override fun isWritable(file: VirtualFile): Boolean = MirrorService.getInstance().isMirrored(file)
}
