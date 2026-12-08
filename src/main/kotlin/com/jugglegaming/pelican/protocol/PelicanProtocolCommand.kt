package com.jugglegaming.pelican.protocol

import com.intellij.ide.impl.OpenProjectTask
import com.intellij.ide.impl.ProjectUtil
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.JBProtocolCommand
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.ui.Messages
import com.jugglegaming.pelican.api.PelicanApiException
import com.jugglegaming.pelican.api.PelicanClient
import com.jugglegaming.pelican.api.RemotePaths
import com.jugglegaming.pelican.mirror.MirrorService
import com.jugglegaming.pelican.settings.PanelStore
import com.jugglegaming.pelican.ui.AddPanelDialog
import com.jugglegaming.pelican.ui.PelicanToolWindowFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.io.path.createDirectories

class PelicanProtocolCommand : JBProtocolCommand("pelican") {
    override suspend fun execute(target: String?, parameters: Map<String, String>, fragment: String?): String? {
        if (target != "open") return "Unknown Pelican action: $target"

        val panelUrl = parameters["panel"]?.let(PelicanClient::normalizePanelUrl)
        if (panelUrl == null || !PelicanClient.isAcceptablePanelUrl(panelUrl)) return "Invalid panel address in the link."
        val uuid = parameters["server"]?.takeIf { UUID_REGEX.matches(it) } ?: return "Invalid server ID in the link."
        val path = RemotePaths.normalize(parameters["path"])
        val isFile = parameters["type"] == "file"
        val code = parameters["code"]?.takeIf { CODE_REGEX.matches(it) }

        if (!ensureSignedIn(panelUrl, code)) return null

        val project = withContext(Dispatchers.EDT) { ProjectUtil.getActiveProject() }
            ?: ProjectManager.getInstance().openProjects.firstOrNull { !it.isDisposed }
            ?: openMirrorProject(panelUrl, uuid)
            ?: return "No project available."

        withContext(Dispatchers.EDT) {
            ProjectUtil.focusProjectWindow(project, true)
            PelicanToolWindowFactory.openServer(project, panelUrl, uuid, path, isFile)
        }
        return null
    }

    private suspend fun ensureSignedIn(panelUrl: String, code: String?): Boolean {
        val store = PanelStore.getInstance()

        val existingWorks = try {
            withContext(Dispatchers.IO) {
                val client = store.client(panelUrl) ?: return@withContext false
                try {
                    client.username()
                    true
                } catch (e: PelicanApiException) {
                    if (e.status != 401 && e.status != 403) throw e
                    false
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LOG.info("Pelican panel check failed", e)
            withContext(Dispatchers.EDT) {
                Messages.showErrorDialog("The panel $panelUrl is not reachable:\n${e.message}", "Pelican")
            }
            return false
        }
        if (existingWorks) return true

        if (code != null) {
            val confirmed = withContext(Dispatchers.EDT) {
                Messages.showYesNoDialog(
                    "Connect IntelliJ to the Pelican panel\n$panelUrl?\n\n" +
                        "Only confirm this if you just clicked “Open in IntelliJ” in the panel yourself. " +
                        "This creates an API key for IntelliJ in your account.",
                    "Connect Pelican Panel",
                    "Connect",
                    "Cancel",
                    Messages.getQuestionIcon(),
                ) == Messages.YES
            }
            if (!confirmed) return false
            return try {
                val result = withContext(Dispatchers.IO) { PelicanClient.exchange(panelUrl, code) }
                val previous = store.find(panelUrl)
                withContext(Dispatchers.IO) {
                    if (previous != null && previous.createdByLink && previous.keyIdentifier.isNotEmpty()) {
                        runCatching { PelicanClient(panelUrl, result.apiKey).deleteApiKey(previous.keyIdentifier) }
                    }
                    store.save(panelUrl, result.username, result.apiKey, createdByLink = true)
                }
                MirrorService.notify(null, "Connected to $panelUrl as ${result.username}.")
                true
            } catch (e: Exception) {
                LOG.info("Pelican code exchange failed", e)
                withContext(Dispatchers.EDT) {
                    Messages.showErrorDialog(
                        "Automatic sign-in failed:\n${e.message}\n\n" +
                            "Is the “intellij-open” plugin installed in the panel? You can also sign in with an API key.",
                        "Pelican",
                    )
                }
                manualSignIn(panelUrl)
            }
        }

        return manualSignIn(panelUrl)
    }

    private suspend fun manualSignIn(panelUrl: String): Boolean = withContext(Dispatchers.EDT) {
        AddPanelDialog(null, panelUrl).showAndGet()
    }

    private suspend fun openMirrorProject(panelUrl: String, uuid: String): Project? {
        val dir = MirrorService.getInstance().serverRoot(panelUrl, uuid)
        withContext(Dispatchers.IO) { dir.createDirectories() }
        return ProjectUtil.openOrImportAsync(dir, OpenProjectTask { })
    }

    private companion object {
        val LOG = logger<PelicanProtocolCommand>()
        val UUID_REGEX = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
        val CODE_REGEX = Regex("^[A-Za-z0-9]{32,128}$")
    }
}
