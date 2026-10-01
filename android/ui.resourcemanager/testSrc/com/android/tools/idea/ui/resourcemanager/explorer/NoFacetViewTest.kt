/*
 * Copyright (C) 2026 The Android Open Source Project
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
package com.android.tools.idea.ui.resourcemanager.explorer

import com.android.tools.idea.projectsystem.AndroidProjectSystem
import com.android.tools.idea.projectsystem.ProjectSystemService
import com.android.tools.idea.projectsystem.ProjectSystemSyncManager
import com.android.tools.idea.projectsystem.ProjectSystemSyncManager.SyncReason.Companion.PROJECT_LOADED
import com.android.tools.idea.projectsystem.ProjectSystemSyncManager.SyncReason.Companion.PROJECT_MODIFIED
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.UI
import com.intellij.openapi.project.Project
import com.intellij.testFramework.ApplicationRule
import com.intellij.testFramework.DisposableRule
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.replaceService
import javax.swing.JEditorPane
import javax.swing.event.HyperlinkEvent
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class NoFacetViewTest {
  @get:Rule val applicationRule = ApplicationRule()
  @get:Rule val disposableRule = DisposableRule()

  @Test
  fun showsAndInvokesAvailableAction(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val action = RecordingAction()
    val project = mock<Project>()
    val pane = createPane(project, action)
    assertTrue(visibleText(pane).contains("Add Android module"))
    assertTrue(pane.text.contains("href=\"#sync\""))
    activate(pane, "#sync")
    assertEquals(1, action.updates)
    assertEquals(1, action.invocations)
    assertSame(project, action.project)
  }

  @Test
  fun hidesUnavailableActionAndIgnoresActivation(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val pane = createPane(mock(), null)
    assertFalse(visibleText(pane).contains("Add Android module"))
    assertFalse(pane.text.contains("href=\"#sync\""))
    assertTrue(visibleText(pane).contains("Sync project"))
    assertTrue(pane.text.contains("href=\"#newmodule\""))
    activate(pane, "#sync")
  }

  @Test
  fun ignoresUnavailableActionActivation(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    activate(createPane(mock(), null), "#sync")
  }

  @Test
  fun doesNotInvokeDisabledAction(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val action = RecordingAction(enabled = false)
    val pane = createPane(mock(), action)
    assertTrue(visibleText(pane).contains("Add Android module"))
    activate(pane, "#sync")
    assertEquals(1, action.updates)
    assertEquals(0, action.invocations)
  }

  @Test
  fun preservesSyncWithAndWithoutAction(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    for (action in listOf(null, RecordingAction())) {
      for (initialized in listOf(false, true)) {
        val syncManager = mock<ProjectSystemSyncManager>()
        val projectSystem = mock<AndroidProjectSystem>()
        whenever(projectSystem.getSyncManager()).thenReturn(syncManager)
        val service = mock<ProjectSystemService>()
        whenever(service.projectSystem).thenReturn(projectSystem)
        val project = mock<Project>()
        whenever(project.isInitialized).thenReturn(initialized)
        whenever(project.getService(ProjectSystemService::class.java)).thenReturn(service)
        val pane = createPane(project, action)
        activate(pane, "#newmodule")
        verify(syncManager).requestSyncProject(if (initialized) PROJECT_MODIFIED else PROJECT_LOADED)
        if (action != null) {
          assertEquals(0, action.updates)
          assertEquals(0, action.invocations)
        }
      }
    }
  }

  @Test
  fun doesNotRequestSyncWhileSyncIsInProgress(): Unit = timeoutRunBlocking(context = Dispatchers.UI) {
    val syncManager = mock<ProjectSystemSyncManager>()
    whenever(syncManager.isSyncInProgress()).thenReturn(true)
    val projectSystem = mock<AndroidProjectSystem>()
    whenever(projectSystem.getSyncManager()).thenReturn(syncManager)
    val service = mock<ProjectSystemService>()
    whenever(service.projectSystem).thenReturn(projectSystem)
    val project = mock<Project>()
    whenever(project.getService(ProjectSystemService::class.java)).thenReturn(service)
    activate(createPane(project, null), "#newmodule")
    verify(syncManager, never()).requestSyncProject(any())
  }

  private fun createPane(project: Project, action: AnAction?): JEditorPane {
    val manager = mock<ActionManager>()
    whenever(manager.getAction("NewModule")).thenReturn(action)
    ApplicationManager.getApplication().replaceService(ActionManager::class.java, manager, disposableRule.disposable)
    return NoFacetView(project).components.single() as JEditorPane
  }

  private fun visibleText(pane: JEditorPane): String = pane.document.getText(0, pane.document.length).replace(Regex("\\s+"), " ")

  private fun activate(pane: JEditorPane, link: String) {
    val event = HyperlinkEvent(pane, HyperlinkEvent.EventType.ACTIVATED, null, link)
    pane.hyperlinkListeners.forEach { it.hyperlinkUpdate(event) }
  }

  private class RecordingAction(private val enabled: Boolean = true) : AnAction() {
    var updates = 0
    var invocations = 0
    var project: Project? = null

    override fun update(e: AnActionEvent) {
      updates++
      e.presentation.isEnabled = enabled
    }

    override fun actionPerformed(e: AnActionEvent) {
      invocations++
      project = e.getData(CommonDataKeys.PROJECT)
    }
  }
}
