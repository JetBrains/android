/*
 * Copyright (C) 2025 The Android Open Source Project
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
package com.android.screenshottest.ui

import androidx.compose.ui.awt.ComposePanel
import com.android.tools.idea.testartifacts.instrumented.testsuite.model.AndroidTestCaseResult
import com.android.tools.idea.testartifacts.instrumented.testsuite.view.ImageWithToolbarPanel
import com.android.tools.idea.testartifacts.instrumented.testsuite.view.ScreenshotViewType
import com.android.tools.idea.testing.AndroidProjectRule
import com.intellij.openapi.actionSystem.ActionToolbar
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.ui.OnePixelSplitter
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import java.awt.Container
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JSeparator
import javax.swing.event.ListDataEvent
import javax.swing.event.ListDataListener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito.mock

class PreviewDetailsPanelTest {

  @get:Rule val projectRule = AndroidProjectRule.inMemory()

  @get:Rule val temporaryFolder = TemporaryFolder()

  @Test
  fun testSwitchToSinglePreview() = runInEdtAndWait {
    val panel = PreviewDetailsPanel(projectRule.project)
    val details =
      PreviewDetails(
        testId = "test1",
        className = "Class",
        methodName = "method",
        previewName = "preview",
        testResult = AndroidTestCaseResult.PASSED,
      )
    val toolbar = ComposePanel()

    panel.displayPreviews(listOf(details), ScreenshotViewType.NEW, toolbar)

    val visibleComponents = panel.components.filter { it.isVisible }
    assertEquals(1, visibleComponents.size)

    val activePanel = visibleComponents[0] as JPanel
    // Check for structure specific to single preview (OnePixelSplitter)
    val hasSplitter = activePanel.components.any { OnePixelSplitter::class.java.isInstance(it) }
    assertTrue("Single preview should contain a OnePixelSplitter", hasSplitter)
  }

  @Test
  fun testSwitchToMultiplePreviews() = runInEdtAndWait {
    val panel = PreviewDetailsPanel(projectRule.project)
    val details1 =
      PreviewDetails(
        testId = "test1",
        className = "Class",
        methodName = "method",
        previewName = "preview1",
        testResult = AndroidTestCaseResult.PASSED,
      )
    val details2 =
      PreviewDetails(
        testId = "test2",
        className = "Class",
        methodName = "method",
        previewName = "preview2",
        testResult = AndroidTestCaseResult.PASSED,
      )

    val toolbar = ComposePanel()

    panel.displayPreviews(listOf(details1, details2), ScreenshotViewType.NEW, toolbar)

    val visibleComponents = panel.components.filter { it.isVisible }
    assertEquals(1, visibleComponents.size)

    val activePanel = visibleComponents[0] as JPanel
    // Check for structure specific to multiple preview (JBScrollPane)
    val hasScrollPane = activePanel.components.any { it is JBScrollPane }
    assertTrue("Multiple preview should contain a JBScrollPane", hasScrollPane)
  }

  @Test
  fun testMultiplePreviewsWithSingleItemAndNoToolbar() = runInEdtAndWait {
    val panel = PreviewDetailsPanel(projectRule.project)
    val details =
      PreviewDetails(
        testId = "test1",
        className = "Class",
        methodName = "method",
        previewName = "preview",
        testResult = AndroidTestCaseResult.PASSED,
      )

    panel.displayPreviews(listOf(details), ScreenshotViewType.NEW, null)

    val visibleComponents = panel.components.filter { it.isVisible }
    assertEquals(1, visibleComponents.size)

    val activePanel = visibleComponents[0] as JPanel
    // Should be multiple view (JBScrollPane)
    val hasScrollPane = activePanel.components.any { it is JBScrollPane }
    assertTrue("Should fallback to multiple preview (JBScrollPane) when no toolbar", hasScrollPane)
  }

  @Test
  fun testJBListVirtualization() = runInEdtAndWait {
    val panel = PreviewDetailsPanel(projectRule.project)
    val detailsList =
      (1..10).map { i ->
        PreviewDetails(
          testId = "test$i",
          className = "Class",
          methodName = "method",
          previewName = "preview$i",
          testResult = AndroidTestCaseResult.PASSED,
        )
      }

    panel.displayPreviews(detailsList, ScreenshotViewType.NEW, null)

    val visibleComponents = panel.components.filter { it.isVisible }
    val activePanel = visibleComponents[0] as JPanel
    val scrollPane = activePanel.components.find { it is JBScrollPane } as JBScrollPane
    val list = scrollPane.viewport.view as JList<*>

    assertEquals(1, list.model.size) // One MethodGroup
    val group = list.model.getElementAt(0) as MethodGroup
    assertEquals(10, group.previews.size)
  }

  @Test
  fun testPlaceholdersForNullPaths() = runInEdtAndWait {
    val panel = PreviewDetailsPanel(projectRule.project)
    val details =
      PreviewDetails(
        testId = "test1",
        className = "Class",
        methodName = "method",
        previewName = "preview",
        testResult = AndroidTestCaseResult.PASSED,
        srcImagePath = null,
        diffImagePath = null,
        destImagePath = null,
      )
    val toolbar = ComposePanel()

    panel.displayPreviews(
      listOf(details),
      ScreenshotViewType.ALL, // Use ALL to check all 3 panels
      toolbar,
    )

    // Find the ImageWithToolbarPanels
    val newPanel = findImagePanel(panel, ScreenshotViewType.NEW)
    val diffPanel = findImagePanel(panel, ScreenshotViewType.DIFF)
    val refPanel = findImagePanel(panel, ScreenshotViewType.REFERENCE)

    assertNotNull("New Image Panel should exist", newPanel)
    assertNotNull("Diff Image Panel should exist", diffPanel)
    assertNotNull("Reference Image Panel should exist", refPanel)

    assertEquals("No New Image", getPlaceholderText(newPanel!!))
    assertEquals("No Difference", getPlaceholderText(diffPanel!!)) // Passed test
    assertEquals("No Reference Image", getPlaceholderText(refPanel!!))
  }

  @Test
  fun testPlaceholdersForFailedTest() = runInEdtAndWait {
    val panel = PreviewDetailsPanel(projectRule.project)
    val details =
      PreviewDetails(
        testId = "test1",
        className = "Class",
        methodName = "method",
        previewName = "preview",
        testResult = AndroidTestCaseResult.FAILED,
        srcImagePath = null,
        diffImagePath = null, // Missing diff image for failed test
        destImagePath = null,
      )
    val toolbar = ComposePanel()

    panel.displayPreviews(listOf(details), ScreenshotViewType.ALL, toolbar)

    val diffPanel = findImagePanel(panel, ScreenshotViewType.DIFF)
    assertNotNull("Diff Image Panel should exist", diffPanel)

    assertEquals("No Diff Image", getPlaceholderText(diffPanel!!))
  }

  @Test
  fun testPlaceholdersForSizeMismatch() = runInEdtAndWait {
    val panel = PreviewDetailsPanel(projectRule.project)
    val details =
      PreviewDetails(
        testId = "test1",
        className = "Class",
        methodName = "method",
        previewName = "preview",
        testResult = AndroidTestCaseResult.FAILED,
        srcImagePath = null,
        diffImagePath = null,
        destImagePath = null,
        isSizeMismatch = true,
      )
    val toolbar = ComposePanel()

    panel.displayPreviews(listOf(details), ScreenshotViewType.ALL, toolbar)

    val diffPanel = findImagePanel(panel, ScreenshotViewType.DIFF)
    assertNotNull("Diff Image Panel should exist", diffPanel)

    assertEquals("Size Mismatch", getPlaceholderText(diffPanel!!))
  }

  @Test
  fun testToolbarActionsCreated() = runInEdtAndWait {
    val panel = PreviewDetailsPanel(projectRule.project)
    val details =
      PreviewDetails(
        testId = "test1",
        className = "Class",
        methodName = "method",
        previewName = "preview",
        testResult = AndroidTestCaseResult.PASSED,
      )
    val toolbar = ComposePanel()

    panel.displayPreviews(listOf(details), ScreenshotViewType.ALL, toolbar)

    val actionToolbar = findActionToolbar(panel)
    assertNotNull("ActionToolbar should be created", actionToolbar)

    val actions = actionToolbar!!.actionGroup.getChildren(null)
    assertTrue("Toolbar should contain actions", actions.isNotEmpty())

    // Verify expected actions are present (by checking some names or types if possible,
    // or just count. The standard actions are: Chessboard, Grid, Separator, ZoomOut, ZoomIn, 1:1,
    // Fit)
    // We expect at least 6 items (including separator).
    assertTrue("Toolbar should have multiple actions", actions.size >= 6)
  }

  @Test
  fun testDuplicateMethodNamesInDifferentClasses() = runInEdtAndWait {
    val panel = PreviewDetailsPanel(projectRule.project)
    val details1 =
      PreviewDetails(
        testId = "test1",
        className = "com.example.ClassA",
        methodName = "commonMethod",
        previewName = "preview1",
        testResult = AndroidTestCaseResult.PASSED,
      )
    val details2 =
      PreviewDetails(
        testId = "test2",
        className = "com.example.ClassB",
        methodName = "commonMethod",
        previewName = "preview1",
        testResult = AndroidTestCaseResult.PASSED,
      )
    val details3 =
      PreviewDetails(
        testId = "test3",
        className = "com.example.ClassC",
        methodName = "uniqueMethod",
        previewName = "preview1",
        testResult = AndroidTestCaseResult.PASSED,
      )

    panel.displayPreviews(listOf(details1, details2, details3), ScreenshotViewType.NEW, null)

    val visibleComponents = panel.components.filter { it.isVisible }
    assertEquals(1, visibleComponents.size)
    val activePanel = visibleComponents[0] as JPanel

    val labels = findLabelsInScrollPaneContent(activePanel)

    // ClassA.commonMethod and ClassB.commonMethod should be disambiguated
    assertTrue("Should contain ClassA.commonMethod", labels.contains("ClassA.commonMethod"))
    assertTrue("Should contain ClassB.commonMethod", labels.contains("ClassB.commonMethod"))
    // uniqueMethod should stay as is
    assertTrue("Should contain uniqueMethod", labels.contains("uniqueMethod"))
  }

  @Test
  fun testScreenshotAttributesView_withNullDestImagePath() = runInEdtAndWait {
    val panel = PreviewDetailsPanel(projectRule.project)
    val details =
      PreviewDetails(
        testId = "test1",
        className = "Class",
        methodName = "method",
        previewName = "preview",
        testResult = AndroidTestCaseResult.PASSED,
        destImagePath = null,
      )
    val toolbar = ComposePanel()

    panel.displayPreviews(listOf(details), ScreenshotViewType.NEW, toolbar)

    assertTrue(panel.screenshotAttributesView.state.refLocation == "N/A")
  }

  @Test
  fun testScreenshotAttributesView_withNonExistentDestImagePath() = runInEdtAndWait {
    val panel = PreviewDetailsPanel(projectRule.project)
    val details =
      PreviewDetails(
        testId = "test1",
        className = "Class",
        methodName = "method",
        previewName = "preview",
        testResult = AndroidTestCaseResult.PASSED,
        destImagePath = "non_existent_ref.png",
      )
    val toolbar = ComposePanel()

    panel.displayPreviews(listOf(details), ScreenshotViewType.NEW, toolbar)

    assertTrue(panel.screenshotAttributesView.state.refLocation == "N/A")
  }

  @Test
  fun testMethodGroupRendererContainsDivider() = runInEdtAndWait {
    val panel = PreviewDetailsPanel(projectRule.project)
    val details1 =
      PreviewDetails(
        testId = "test1",
        className = "Class",
        methodName = "method",
        previewName = "preview1",
        testResult = AndroidTestCaseResult.PASSED,
      )
    val details2 =
      PreviewDetails(
        testId = "test2",
        className = "Class",
        methodName = "method",
        previewName = "preview2",
        testResult = AndroidTestCaseResult.PASSED,
      )

    panel.displayPreviews(listOf(details1, details2), ScreenshotViewType.NEW, null)

    val visibleComponents = panel.components.filter { it.isVisible }
    val activePanel = visibleComponents[0] as JPanel
    val scrollPane = activePanel.components.find { it is JBScrollPane } as JBScrollPane
    val list = scrollPane.viewport.view as JList<MethodGroup>

    val cellRenderer = list.cellRenderer
    val rendererComponent = cellRenderer.getListCellRendererComponent(list, list.model.getElementAt(0), 0, false, false) as JPanel

    val hasSeparator = rendererComponent.components.any { it is JSeparator }
    assertTrue("MethodGroupRenderer should contain a JSeparator divider", hasSeparator)
  }

  @Test
  fun testSinglePreviewContainsDivider() = runInEdtAndWait {
    val panel = PreviewDetailsPanel(projectRule.project)
    val details =
      PreviewDetails(
        testId = "test1",
        className = "Class",
        methodName = "method",
        previewName = "preview",
        testResult = AndroidTestCaseResult.PASSED,
      )
    val toolbar = ComposePanel()

    panel.displayPreviews(listOf(details), ScreenshotViewType.NEW, toolbar)

    val visibleComponents = panel.components.filter { it.isVisible }
    val activePanel = visibleComponents[0] as JPanel
    val splitter = activePanel.components.find { it is OnePixelSplitter } as OnePixelSplitter
    val topContainer = splitter.firstComponent as JPanel

    fun containsSeparator(container: Container): Boolean {
      for (comp in container.components) {
        if (comp is JSeparator) return true
        if (comp is Container && containsSeparator(comp)) return true
      }
      return false
    }

    assertTrue(
      "Single preview panel should contain a JSeparator divider",
      containsSeparator(topContainer),
    )
  }

  @Test
  fun testStreamingResultsOnlyUpdateChangedRows() = runInEdtAndWait {
    val panel = PreviewDetailsPanel(projectRule.project)
    val a1 = preview("a1", method = "a")
    val b1 = preview("b1", method = "b")
    val b2 = preview("b2", method = "b")
    val c1 = preview("c1", method = "c")
    panel.displayPreviews(listOf(a1, b1), ScreenshotViewType.NEW, null)
    val list = findPreviewList(panel)
    val events = recordListEvents(list)

    // A new preview for the last method only changes that row.
    panel.displayPreviews(listOf(a1, b1, b2), ScreenshotViewType.NEW, null)
    assertEquals(listOf("changed 1..1"), events)
    assertEquals(listOf(b1, b2), (list.model.getElementAt(1) as MethodGroup).previews)

    // A preview for a new method appends a row.
    events.clear()
    panel.displayPreviews(listOf(a1, b1, b2, c1), ScreenshotViewType.NEW, null)
    assertEquals(listOf("added 2..2"), events)

    // The same previews don't touch the model at all.
    events.clear()
    panel.displayPreviews(listOf(a1, b1, b2, c1), ScreenshotViewType.NEW, null)
    assertEquals(emptyList<String>(), events)

    // Fewer previews remove the trailing rows.
    events.clear()
    panel.displayPreviews(listOf(a1), ScreenshotViewType.NEW, null)
    assertEquals(listOf("removed 1..2"), events)
    assertEquals(1, list.model.size)
  }

  @Test
  fun testViewTypeChangeRebuildsAllRows() = runInEdtAndWait {
    val panel = PreviewDetailsPanel(projectRule.project)
    val previews = listOf(preview("a1", method = "a"), preview("b1", method = "b"))
    panel.displayPreviews(previews, ScreenshotViewType.NEW, null)
    val list = findPreviewList(panel)
    val events = recordListEvents(list)

    panel.displayPreviews(previews, ScreenshotViewType.DIFF, null)

    // Row heights depend on the view type, so every row is measured again.
    assertEquals(listOf("removed 0..1", "added 0..1"), events)
  }

  @Test
  fun testRenderingRowsRepeatedlyDecodesEachImageOnce() = runInEdtAndWait {
    val decodedPaths = mutableListOf<String>()
    val decodeExecutor = ManualExecutorService()
    val loader =
      ThumbnailLoader(
        executor = decodeExecutor,
        decode = {
          decodedPaths.add(it)
          mock()
        },
      )
    val panel = PreviewDetailsPanel(projectRule.project, thumbnailLoader = loader)
    val previews =
      (1..4).flatMap { m -> (1..5).map { p -> preview("m${m}p$p", method = "m$m", srcImagePath = "/img/m${m}p$p.png") } }
    panel.displayPreviews(previews, ScreenshotViewType.NEW, null)
    val list = findPreviewList(panel)

    // Simulate the list painting every row several times while decodes are still running, then
    // after they complete.
    repeat(3) {
      paintAllRows(list)
      paintAllRows(list)
      decodeExecutor.runAll()
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    }
    paintAllRows(list)

    assertEquals(previews.map { it.srcImagePath }.toSet(), decodedPaths.toSet())
    assertEquals("Each image should be decoded exactly once", previews.size, decodedPaths.size)
  }

  @Test
  fun testSinglePreviewLoadsFullImageOnProvidedExecutor() = runInEdtAndWait {
    val imageFile = temporaryFolder.newFile("new.png")
    ImageIO.write(BufferedImage(10, 10, BufferedImage.TYPE_INT_ARGB), "png", imageFile)
    val imageExecutor = ManualExecutorService()
    val panel = PreviewDetailsPanel(projectRule.project, imageLoadExecutor = imageExecutor)

    panel.displayPreviews(
      listOf(preview("p", method = "m", srcImagePath = imageFile.absolutePath)),
      ScreenshotViewType.NEW,
      ComposePanel(),
    )
    val newPanel = findImagePanel(panel, ScreenshotViewType.NEW)
    assertNotNull(newPanel)
    assertFalse("The image should load in the background", newPanel!!.hasImage())

    imageExecutor.runAll()
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()

    assertTrue("The image should be loaded", newPanel.hasImage())
  }

  private fun preview(name: String, method: String, srcImagePath: String? = null) =
    PreviewDetails(
      testId = "Class.$method.$name",
      className = "Class",
      methodName = method,
      previewName = name,
      testResult = AndroidTestCaseResult.PASSED,
      srcImagePath = srcImagePath,
    )

  @Suppress("UNCHECKED_CAST")
  private fun findPreviewList(panel: PreviewDetailsPanel): JList<MethodGroup> {
    val activePanel = panel.components.first { it.isVisible } as JPanel
    val scrollPane = activePanel.components.find { it is JBScrollPane } as JBScrollPane
    return scrollPane.viewport.view as JList<MethodGroup>
  }

  private fun recordListEvents(list: JList<*>): MutableList<String> {
    val events = mutableListOf<String>()
    list.model.addListDataListener(
      object : ListDataListener {
        override fun intervalAdded(e: ListDataEvent) {
          events.add("added ${e.index0}..${e.index1}")
        }

        override fun intervalRemoved(e: ListDataEvent) {
          events.add("removed ${e.index0}..${e.index1}")
        }

        override fun contentsChanged(e: ListDataEvent) {
          events.add("changed ${e.index0}..${e.index1}")
        }
      }
    )
    return events
  }

  private fun paintAllRows(list: JList<MethodGroup>) {
    for (i in 0 until list.model.size) {
      list.cellRenderer.getListCellRendererComponent(list, list.model.getElementAt(i), i, false, false)
    }
  }

  private fun findLabelsInScrollPaneContent(container: Container): List<String> {
    val scrollPane = container.components.find { it is JBScrollPane } as? JBScrollPane ?: return emptyList()
    val viewport = scrollPane.viewport
    val view = viewport.view

    if (view is JList<*>) {
      val model = view.model
      val result = mutableListOf<String>()
      for (i in 0 until model.size) {
        val element = model.getElementAt(i)
        if (element is MethodGroup) {
          result.add(element.labelText)
        }
      }
      return result
    }

    val contentPanel = view as? Container ?: return emptyList()

    return contentPanel.components.filterIsInstance<JBLabel>().map { it.text }
  }

  private fun findImagePanel(
    container: Container,
    type: ScreenshotViewType,
  ): ImageWithToolbarPanel? {
    if (container is ImageWithToolbarPanel && container.title == type) {
      return container
    }
    for (component in container.components) {
      if (component is Container) {
        val found = findImagePanel(component, type)
        if (found != null) return found
      }
    }
    return null
  }

  private fun findActionToolbar(container: Container): ActionToolbar? {
    if (container is ActionToolbar) {
      return container
    }
    for (component in container.components) {
      if (component is Container) {
        val found = findActionToolbar(component)
        if (found != null) return found
      }
    }
    return null
  }

  private fun getPlaceholderText(panel: ImageWithToolbarPanel): String? {
    val scrollPane = panel.components.find { it is JScrollPane } as? JScrollPane
    val view = scrollPane?.viewport?.view
    return (view as? JBLabel)?.text
  }
}
