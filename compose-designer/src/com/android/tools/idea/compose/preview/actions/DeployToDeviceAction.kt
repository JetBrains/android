/*
 * Copyright (C) 2020 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.tools.idea.compose.preview.actions

import com.android.tools.compose.COMPOSE_PREVIEW_ACTIVITY_FQN
import com.android.tools.idea.compose.preview.message
import com.android.tools.idea.compose.preview.runconfiguration.ComposePreviewRunConfiguration
import com.android.tools.idea.compose.preview.runconfiguration.ComposePreviewRunConfigurationType
import com.android.tools.idea.compose.preview.util.previewElement
import com.android.tools.idea.preview.essentials.PreviewEssentialsModeManager
import com.android.tools.idea.projectsystem.getModuleSystem
import com.android.tools.idea.projectsystem.isTestFile
import com.android.tools.idea.util.findAndroidModule
import com.android.tools.preview.ComposePreviewElement
import com.android.tools.preview.ParametrizedComposePreviewElementInstance
import com.intellij.execution.ProgramRunnerUtil
import com.intellij.execution.RunManager
import com.intellij.execution.RunnerAndConfigurationSettings
import com.intellij.execution.configurations.runConfigurationType
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import icons.StudioIcons.Compose.Toolbar.RUN_ON_DEVICE
import org.jetbrains.kotlin.idea.base.util.module

/** Action to run a Compose Preview on a device/emulator. */
internal class DeployToDeviceAction(
  private val executeConfiguration: (RunnerAndConfigurationSettings) -> Unit = {
    ProgramRunnerUtil.executeConfiguration(it, DefaultRunExecutor.getRunExecutorInstance())
  }
) : AnAction(message("action.run.title"), message("action.run.description"), RUN_ON_DEVICE) {
  override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

  override fun actionPerformed(e: AnActionEvent) {
    e.dataContext.previewElement()?.let {
      val psiElement = it.previewElementDefinition?.element
      val project = psiElement?.project ?: return@actionPerformed
      val module = psiElement.module?.findAndroidModule() ?: return@actionPerformed

      runPreviewConfiguration(project, module, it)
    }
  }

  override fun update(e: AnActionEvent) {
    super.update(e)
    val isTestFile = e.dataContext.previewElement()?.previewBody?.let { isTestFile(it.project, it.virtualFile) } ?: false
    e.presentation.apply {
      val isEssentialsModeEnabled = PreviewEssentialsModeManager.isEssentialsModeEnabled
      isEnabled = !isTestFile && !isEssentialsModeEnabled
      isVisible = true
      description =
        if (isTestFile) message("action.run.description.test.files")
        else {
          if (isEssentialsModeEnabled) message("action.run.essentials.mode.description") else message("action.run.description")
        }
    }
  }

  private fun runPreviewConfiguration(project: Project, module: Module, previewElement: ComposePreviewElement<*>) {
    val factory = runConfigurationType<ComposePreviewRunConfigurationType>().configurationFactories[0]
    val composePreviewRunConfiguration =
      ComposePreviewRunConfiguration(project, factory, COMPOSE_PREVIEW_ACTIVITY_FQN).apply {
        name = previewElement.displaySettings.name
        composableMethodFqn = previewElement.methodFqn
        previewElement.previewProviderClassAndIndex()?.let {
          providerClassFqn = it.first
          providerIndex = it.second
        }
        // Use the container module to make sure we also compile the androidTest module when
        // running this configuration.
        val androidHolderModule = module.findAndroidModule()?.getModuleSystem()?.getHolderModule()

        if (androidHolderModule != null) {
          setModule(androidHolderModule)
        } else {
          thisLogger().warn("Unable to find holder module for $module")
        }
      }

    val runManager = RunManager.getInstance(project)
    val configurationAndSettings =
      runManager.getConfigurationSettingsList(ComposePreviewRunConfigurationType::class.java).firstOrNull { settings ->
        val existingConfig = settings.configuration as? ComposePreviewRunConfiguration ?: return@firstOrNull false
        existingConfig.composableMethodFqn == composePreviewRunConfiguration.composableMethodFqn &&
          existingConfig.providerClassFqn == composePreviewRunConfiguration.providerClassFqn &&
          existingConfig.providerIndex == composePreviewRunConfiguration.providerIndex &&
          existingConfig.configurationModule.module == composePreviewRunConfiguration.configurationModule.module
      }
        ?: run {
          runManager.setUniqueNameIfNeeded(composePreviewRunConfiguration)
          runManager
            .createConfiguration(composePreviewRunConfiguration, factory)
            .apply { isTemporary = true }
            .also { configAndSettings -> runManager.addConfiguration(configAndSettings) }
        }
    (configurationAndSettings.configuration as ComposePreviewRunConfiguration).triggerSource =
      ComposePreviewRunConfiguration.TriggerSource.TOOLBAR
    runManager.selectedConfiguration = configurationAndSettings
    executeConfiguration(configurationAndSettings)
  }
}

/**
 * If the [ComposePreviewElement] is a [ParametrizedComposePreviewElementInstance], returns the provider class FQN and the target value
 * index.
 */
private fun ComposePreviewElement<*>.previewProviderClassAndIndex() =
  if (this is ParametrizedComposePreviewElementInstance) Pair(providerClassFqn, index) else null
