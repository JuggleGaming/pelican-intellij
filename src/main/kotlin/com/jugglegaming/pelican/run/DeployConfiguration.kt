package com.jugglegaming.pelican.run

import com.intellij.execution.Executor
import com.intellij.execution.configurations.ConfigurationFactory
import com.intellij.execution.configurations.ConfigurationTypeBase
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.execution.configurations.RunConfigurationBase
import com.intellij.execution.configurations.RunConfigurationOptions
import com.intellij.execution.configurations.RunProfileState
import com.intellij.execution.configurations.RuntimeConfigurationError
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.openapi.components.BaseState
import com.intellij.openapi.options.SettingsEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.IconLoader

class DeployConfigurationType : ConfigurationTypeBase(
    ID,
    "Pelican Deploy",
    "Uploads a file (e.g. your plugin JAR) to a Pelican server and restarts it",
    IconLoader.getIcon("/icons/plugin-icon.svg", DeployConfigurationType::class.java),
) {
    init {
        addFactory(DeployConfigurationFactory(this))
    }

    companion object {
        const val ID = "PelicanDeploy"
    }
}

class DeployConfigurationFactory(type: DeployConfigurationType) : ConfigurationFactory(type) {
    override fun getId() = DeployConfigurationType.ID

    override fun createTemplateConfiguration(project: Project): RunConfiguration =
        DeployConfiguration(project, this, "Pelican Deploy")

    override fun getOptionsClass(): Class<out BaseState> = DeployOptions::class.java
}

class DeployOptions : RunConfigurationOptions() {
    var panelUrl by string("")
    var serverUuid by string("")
    var serverName by string("")
    var localFile by string("build/libs/*.jar")
    var remoteDir by string("/plugins")
    var remoteName by string("")
    var afterUpload by string(AfterUpload.RESTART.name)
    var command by string("")
    var attachConsole by property(true)
}

enum class AfterUpload(val label: String) {
    RESTART("Restart server"),
    COMMAND("Send console command"),
    NOTHING("Nothing"),
    ;

    override fun toString() = label
}

class DeployConfiguration(project: Project, factory: ConfigurationFactory, name: String) :
    RunConfigurationBase<DeployOptions>(project, factory, name) {
    public override fun getOptions(): DeployOptions = super.getOptions() as DeployOptions

    override fun getConfigurationEditor(): SettingsEditor<out RunConfiguration> = DeploySettingsEditor(project)

    override fun checkConfiguration() {
        if (options.panelUrl.isNullOrBlank() || options.serverUuid.isNullOrBlank()) throw RuntimeConfigurationError("No server selected")
        if (options.localFile.isNullOrBlank()) throw RuntimeConfigurationError("No local file specified")
        if (AfterUpload.valueOf(options.afterUpload ?: AfterUpload.RESTART.name) == AfterUpload.COMMAND && options.command.isNullOrBlank()) {
            throw RuntimeConfigurationError("No command specified")
        }
    }

    override fun getState(executor: Executor, environment: ExecutionEnvironment): RunProfileState =
        DeployRunState(project, options)
}
