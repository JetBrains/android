/*
 * Copyright (C) 2019 The Android Open Source Project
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
package com.android.tools.idea.compose.preview.runconfiguration

import com.android.annotations.concurrency.AnyThread
import com.android.tools.idea.compose.preview.hasPreviewElements
import com.android.tools.idea.compose.preview.message
import com.android.tools.idea.execution.common.stats.RunStats
import com.android.tools.idea.run.AndroidRunConfiguration
import com.android.tools.idea.run.AndroidRunConfigurationBase
import com.android.tools.idea.run.ValidationError
import com.google.wireless.android.sdk.stats.AndroidStudioEvent
import com.google.wireless.android.sdk.stats.ComposeDeployEvent
import com.intellij.execution.Executor
import com.intellij.execution.configurations.ConfigurationFactory
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Pair
import com.intellij.platform.ide.progress.runWithModalProgressBlocking
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import org.jdom.Element
import org.jetbrains.android.facet.AndroidFacet
import org.jetbrains.uast.UMethod
import org.jetbrains.uast.toUElementOfType

private const val CONFIGURATION_ELEMENT_NAME = "compose-preview-run-configuration"
private const val COMPOSABLE_FQN_ATR_NAME = "composable-fqn"
private const val PROVIDER_CLASS_FQN_ATR_NAME = "parameter-provider-class-name"
private const val PROVIDER_INDEX_ATR_NAME = "parameter-provider-index"

/**
 * A run configuration to launch the Compose tooling PreviewActivity to a device/emulator passing a
 *
 * @Composable via intent parameter.
 */
open class ComposePreviewRunConfiguration(
  project: Project,
  factory: ConfigurationFactory,
  activityName: String = "androidx.compose.ui.tooling.PreviewActivity",
) :
  /**
   * Compose preview run configuration is considered a test configuration for library projects in order to use the test artifact when
   * performing apk related validations and deployment, because non-test configurations use the main artifact instead, and that would cause
   * validations to fail for library projects, as the main artifact produces an .aar file instead of an .apk file. For application projects,
   * it is not a test configuration, as the preview activity is merged into the main debug apk.
   */
  AndroidRunConfiguration(project, factory, false) {

  /**
   * To be able to support deploying compose preview to devices for library projects, the android test artifact and .apk is used. The
   * validations needed to make sure that is possible to provide this support are already part of [AndroidRunConfigurationBase.validate]
   */
  override fun supportsRunningLibraryProjects(facet: AndroidFacet): Pair<Boolean, String?> = Pair(java.lang.Boolean.TRUE, null)

  override fun isTestConfiguration(): Boolean {
    val facet = getAndroidFacet() ?: return super.isTestConfiguration
    return facet.configuration.isLibraryProject
  }

  override fun checkConfiguration(facet: AndroidFacet): List<ValidationError> {
    return emptyList()
  }

  /** Represents where this Run Configuration was triggered from. */
  enum class TriggerSource(val eventType: ComposeDeployEvent.ComposeDeployEventType) {
    UNKNOWN(ComposeDeployEvent.ComposeDeployEventType.UNKNOWN_EVENT_TYPE),
    TOOLBAR(ComposeDeployEvent.ComposeDeployEventType.DEPLOY_FROM_TOOLBAR),
    GUTTER(ComposeDeployEvent.ComposeDeployEventType.DEPLOY_FROM_GUTTER),
  }

  var triggerSource = TriggerSource.UNKNOWN

  var composableMethodFqn: String? = null
    set(value) {
      field = value
      updateActivityExtraFlags()
    }

  var providerClassFqn: String? = null
    set(value) {
      field = value
      updateActivityExtraFlags()
    }

  var providerIndex: Int = -1
    set(value) {
      field = value
      updateActivityExtraFlags()
    }

  init {
    // This class is open just to be inherited in the tests, and the derived class is available when
    // it needs to be accessed
    // TODO(b/152183413): limit the search to the library scope. We currently use the global scope
    // because SpecificActivityLaunch.State only
    //                    accepts either project or global scope.
    @Suppress("LeakingThis") setLaunchActivity(activityName, true)
  }

  override fun updateExtraRunStats(runStats: RunStats) {
    super.updateExtraRunStats(runStats)
    val studioEvent =
      AndroidStudioEvent.newBuilder()
        .setKind(AndroidStudioEvent.EventKind.COMPOSE_DEPLOY)
        .setComposeDeployEvent(ComposeDeployEvent.newBuilder().setType(triggerSource.eventType))
    runStats.addAdditionalOnCommitEvent(studioEvent)
  }

  private fun updateActivityExtraFlags() {
    ACTIVITY_EXTRA_FLAGS =
      (composableMethodFqn?.let { "--es composable $it" } ?: "") +
        (providerClassFqn?.let { " --es parameterProviderClassName $it" } ?: "") +
        (providerIndex.takeIf { it >= 0 }?.let { " --ei parameterProviderIndex $it" } ?: "")
  }

  override fun readExternal(element: Element) {
    super.readExternal(element)

    element.getChild(CONFIGURATION_ELEMENT_NAME)?.let {
      it.getAttribute(COMPOSABLE_FQN_ATR_NAME)?.let { attr -> composableMethodFqn = attr.value }
      it.getAttribute(PROVIDER_CLASS_FQN_ATR_NAME)?.let { attr -> providerClassFqn = attr.value }
      it.getAttribute(PROVIDER_INDEX_ATR_NAME)?.let { attr -> providerIndex = attr.value.toIntOrNull() ?: -1 }
    }
  }

  override fun writeExternal(element: Element) {
    super.writeExternal(element)

    val configurationElement = Element(CONFIGURATION_ELEMENT_NAME)
    composableMethodFqn?.let { configurationElement.setAttribute(COMPOSABLE_FQN_ATR_NAME, it) }
    providerClassFqn?.let { configurationElement.setAttribute(PROVIDER_CLASS_FQN_ATR_NAME, it) }
    providerIndex.takeIf { it >= 0 }?.let { configurationElement.setAttribute(PROVIDER_INDEX_ATR_NAME, it.toString()) }
    element.addContent(configurationElement)
  }

  override fun validate(executor: Executor?): MutableList<ValidationError> {
    val errors = super.validate(executor)
    if (!isValidComposableSet()) {
      errors.add(ValidationError.fatal(message("run.configuration.no.valid.composable.set", composableMethodFqn ?: "")))
    }
    return errors
  }

  override fun getConfigurationEditor() = ComposePreviewSettingsEditor(project, this)

  /** Returns whether [composableMethodFqn] points to a `@Composable` function annotated with `@Preview`. */
  @AnyThread
  @Suppress("WrongThread") // This method explicitly handles the thread and handles calls from EDT or Background
  private fun isValidComposableSet(): Boolean {
    if (ApplicationManager.getApplication().isDispatchThread) {
      // When executing a configuration, ExecutionManagerImpl#executeConfiguration is called. This
      // first validates the run configuration on the background thread and then runs the
      // configuration on the EDT.
      // However, when executing the configuration on the EDT, the validate method is called again.
      // We need to run the validation logic, which can be slow, on the background.
      // The following will run the validation logic on the background while displaying a popup.
      // The popup has a "cancel" button allowing the user to cancel the operation.
      // The popup will only display if the validation logic takes more than a certain timeout.
      // In the majority of cases we expect the validation logic to run fast enough for the user
      // not to see the popup.
      return runWithModalProgressBlocking(project, message("run.configuration.validating")) { readAction { computeValidComposableSet() } }
    }
    return computeValidComposableSet()
  }

  @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  private fun computeValidComposableSet(): Boolean {
    val composableFqn = composableMethodFqn ?: return false

    JavaPsiFacade.getInstance(project)
      .findClass(composableFqn.substringBeforeLast("."), GlobalSearchScope.projectScope(project))
      ?.findMethodsByName(composableFqn.substringAfterLast("."), true)
      ?.forEach { method -> if (method.toUElementOfType<UMethod>()?.hasPreviewElements() == true) return@computeValidComposableSet true }

    return false
  }
}
