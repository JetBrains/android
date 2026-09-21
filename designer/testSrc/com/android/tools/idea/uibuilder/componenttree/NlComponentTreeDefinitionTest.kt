/*
 * Copyright (C) 2022 The Android Open Source Project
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
package com.android.tools.idea.uibuilder.componenttree

import com.android.AndroidXConstants
import com.android.SdkConstants
import com.android.SdkConstants.ANDROID_URI
import com.android.SdkConstants.ATTR_VISIBILITY
import com.android.SdkConstants.IMAGE_VIEW
import com.android.SdkConstants.MAP_VIEW
import com.android.SdkConstants.TOOLS_URI
import com.android.testutils.ImageDiffUtil
import com.android.testutils.TestUtils
import com.android.testutils.waitForCondition
import com.android.tools.adtui.swing.FakeKeyboard
import com.android.tools.adtui.swing.FakeKeyboardFocusManager
import com.android.tools.adtui.swing.FakeUi
import com.android.tools.adtui.swing.IconLoaderRule
import com.android.tools.adtui.swing.laf.HeadlessTableUI
import com.android.tools.adtui.swing.laf.HeadlessTreeUI
import com.android.tools.adtui.swing.popup.FakeBalloon
import com.android.tools.adtui.swing.popup.JBPopupRule
import com.android.tools.adtui.workbench.AutoHide
import com.android.tools.adtui.workbench.Side
import com.android.tools.adtui.workbench.Split
import com.android.tools.adtui.workbench.ToolContent
import com.android.tools.componenttree.treetable.TreeTableImpl
import com.android.tools.idea.common.SyncNlModel
import com.android.tools.idea.common.error.Issue
import com.android.tools.idea.common.error.IssueModel
import com.android.tools.idea.common.error.IssuePanelService
import com.android.tools.idea.common.error.IssueProvider
import com.android.tools.idea.common.error.NlComponentIssueSource
import com.android.tools.idea.common.error.TestIssue
import com.android.tools.idea.common.fixtures.ComponentDescriptor
import com.android.tools.idea.common.model.ChangeType
import com.android.tools.idea.common.model.DnDTransferComponent
import com.android.tools.idea.common.model.DnDTransferItem
import com.android.tools.idea.common.model.ItemTransferable
import com.android.tools.idea.common.model.NlComponent
import com.android.tools.idea.common.model.NlComponentReference
import com.android.tools.idea.common.surface.DesignSurface
import com.android.tools.idea.projectsystem.GOOGLE_PLAY_SERVICES
import com.android.tools.idea.projectsystem.TestProjectSystem
import com.android.tools.idea.rendering.AndroidBuildTargetReference
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.testing.ui.FileOpenCaptureRule
import com.android.tools.idea.ui.resourcemanager.ResourcePickerDialog
import com.android.tools.idea.uibuilder.NlModelBuilderUtil
import com.android.tools.idea.uibuilder.api.ViewHandler
import com.android.tools.idea.uibuilder.editor.LayoutNavigationManager
import com.android.tools.idea.uibuilder.handlers.ViewHandlerManager
import com.android.tools.idea.uibuilder.scene.SyncLayoutlibSceneManager
import com.google.common.collect.ImmutableCollection
import com.google.common.truth.Truth.assertThat
import com.intellij.ide.impl.HeadlessDataManager
import com.intellij.openapi.application.ApplicationInfo
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ex.ApplicationManagerEx
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.XmlElementFactory
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.RunsInEdt
import com.intellij.ui.UiInterceptors
import com.intellij.ui.UiInterceptors.UiInterceptor
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.UIUtil
import com.intellij.util.ui.tree.TreeUtil
import java.awt.Rectangle
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JTree
import javax.swing.SwingUtilities
import kotlin.time.Duration.Companion.seconds
import org.jetbrains.android.facet.AndroidFacet
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.verify
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

private const val TEST_DATA_PATH = "tools/adt/idea/designer/testData/componenttree"
private const val DIFF_THRESHOLD = 0.01

class NlComponentTreeDefinitionTest {
  private val projectRule = AndroidProjectRule.withSdk()
  private val popupRule = JBPopupRule()
  private val fileOpenRule = FileOpenCaptureRule(projectRule)
  private var testDataPath: Path = Path.of("")

  @get:Rule
  val ruleChain =
    RuleChain.outerRule(IconLoaderRule()) // Must be before AndroidProjectRule
      .around(projectRule)
      .around(popupRule)
      .around(fileOpenRule)
      .around(EdtRule())!!

  @Before
  fun before() {
    testDataPath = TestUtils.resolveWorkspacePathUnchecked(TEST_DATA_PATH)
  }

  @After
  fun after() {
    UiInterceptors.clear()
  }

  @RunsInEdt
  @Test
  fun testSelectionInTreeIsPropagatedToModel() {
    val content = createToolContent()
    val model = createFlowModel()
    val table = attach(content, model)
    val bounds = table.getCellRect(3, 0, true)
    val ui = FakeUi(table)
    ui.mouse.click(bounds.centerX.toInt(), bounds.centerY.toInt())
    UIUtil.dispatchAllInvocationEvents()

    val selection = model.surface.selectionModel.selection
    assertThat(selection).hasSize(1)
    assertThat(selection.first().tagName).isEqualTo(SdkConstants.SWITCH)
  }

  @RunsInEdt
  @Test
  fun testSelectionInModelIsShownInTree() {
    val content = createToolContent()
    val model = createFlowModel()
    val table = attach(content, model)
    val selectionModel = model.surface.selectionModel
    selectionModel.setSelection(listOf(model.treeReader.find("b")!!))

    assertThat(table.selectedRow).isEqualTo(2)
  }

  @RunsInEdt
  @Test
  fun testStructureChange() {
    val content = createToolContent()
    val model = createFlowModel()
    val table = attach(content, model)
    assertThat(dumpTree(table.tree))
      .isEqualTo(
        """
        <android.support.constraint.ConstraintLayout>
          <TextView>
          <Button>
          <Switch>
          <android.support.constraint.helper.Flow>
            @id/a
            @id/b
            @id/c
            @id/include
            @id/linear
          <include>
          <LinearLayout>
            <CheckBox>
        """
          .trimIndent()
      )

    // Change the model by adding another TextView to the ConstraintLayout
    val constraint = model.treeReader.components.first()
    val newTag = XmlElementFactory.getInstance(model.project).createTagFromText("<TextView android.text=\"Hello\"/>")
    constraint.addChild(NlComponent(model, newTag))

    // Notify the component tree
    model.notifyModified(ChangeType.ADD_COMPONENTS)
    UIUtil.dispatchAllInvocationEvents()

    assertThat(dumpTree(table.tree))
      .isEqualTo(
        """
        <android.support.constraint.ConstraintLayout>
          <TextView>
          <Button>
          <Switch>
          <android.support.constraint.helper.Flow>
            @id/a
            @id/b
            @id/c
            @id/include
            @id/linear
          <include>
          <LinearLayout>
            <CheckBox>
          <TextView>
        """
          .trimIndent()
      )
  }

  @RunsInEdt
  @Test
  fun testComponentActivation() {
    projectRule.fixture.addFileToProject("res/layout/other.xml", "<TextView android:id=\"@id/d\"/>")
    projectRule.mockProjectService(LayoutNavigationManager::class.java)
    val content = createToolContent()
    val model = createFlowModel()
    val table = attach(content, model)
    val rowWithInclude = 10
    assertThat((table.getValueAt(rowWithInclude, 0) as? NlComponent)?.tagName).isEqualTo(SdkConstants.TAG_INCLUDE)
    val bounds = table.getCellRect(rowWithInclude, 0, true) // <include>
    val ui = FakeUi(table)
    ui.mouse.doubleClick(bounds.centerX.toInt(), bounds.centerY.toInt())
    UIUtil.dispatchAllInvocationEvents()

    // Activating an include component should open the associated layout file: other.xml
    val v1 = ArgumentCaptor.forClass(VirtualFile::class.java)
    val v2 = ArgumentCaptor.forClass(VirtualFile::class.java)
    verify(LayoutNavigationManager.getInstance(projectRule.project)).pushFile(v1.capture(), v2.capture())
    assertThat(v1.value.path).endsWith("some_layout.xml")
    assertThat(v2.value.path).endsWith("other.xml")
  }

  @RunsInEdt
  @Test
  fun testReferenceActivation() {
    val content = createToolContent()
    val model = createFlowModel()
    val table = attach(content, model)
    table.tableModel
    val bounds = table.getCellRect(6, 0, true) // "@id/b"
    val ui = FakeUi(table)
    ui.mouse.doubleClick(bounds.centerX.toInt(), bounds.centerY.toInt())
    UIUtil.dispatchAllInvocationEvents()

    // Activating a reference should select the component being referenced: the Button
    val selection = model.surface.selectionModel.selection
    assertThat(selection).hasSize(1)
    assertThat(selection.first().tagName).isEqualTo(SdkConstants.BUTTON)
  }

  @RunsInEdt
  @Test
  fun testGotoDeclarationFromKeyboard() {
    HeadlessDataManager.fallbackToProductionDataManager(projectRule.testRootDisposable)

    val content = createToolContent()
    val model = createFlowModel()
    val table = attach(content, model)
    val textView = model.treeReader.find("a")!!
    model.surface.selectionModel.setSelection(listOf(textView))
    val ui = FakeUi(table)
    val focusManager = FakeKeyboardFocusManager(projectRule.testRootDisposable)
    focusManager.focusOwner = table

    ui.keyboard.press(FakeKeyboard.MENU_KEY_CODE)
    ui.keyboard.pressAndRelease(KeyEvent.VK_B)
    ui.keyboard.release(FakeKeyboard.MENU_KEY_CODE)
    fileOpenRule.checkEditor("some_layout.xml", 6, "<TextView")
  }

  @RunsInEdt
  @Test
  fun testComponentToComponentDnD() {
    val content = createToolContent()
    val model = createFlowModel()
    val table = attach(content, model)
    val tableModel = table.tableModel
    val textA = model.treeReader.find("a")!!
    val button = model.treeReader.find("b")!!
    val linear = model.treeReader.find("linear")!!
    val data = tableModel.createTransferable(textA)!!
    assertThat(data.isDataFlavorSupported(ItemTransferable.DESIGNER_FLAVOR)).isTrue()
    assertThat(tableModel.canInsert(linear, data)).isTrue()
    assertThat(tableModel.canInsert(button, data)).isFalse()

    // Move TextView "a" from the constraint layout to the linear layout
    tableModel.insert(linear, data, before = null, isMove = true, listOf(textA))
    UIUtil.dispatchAllInvocationEvents()

    TreeUtil.expandAll(table.tree)
    assertThat(dumpTree(table.tree))
      .isEqualTo(
        """
        <android.support.constraint.ConstraintLayout>
          <Button>
          <Switch>
          <android.support.constraint.helper.Flow>
            @id/b
            @id/c
            @id/include
            @id/linear
          <include>
          <LinearLayout>
            <CheckBox>
            <TextView>
        """
          .trimIndent()
      )
  }

  @RunsInEdt
  @Test
  fun testMoveComponentToConstraintHelperDnD() {
    val content = createToolContent()
    val model = createFlowModel()
    val table = attach(content, model)
    val tableModel = table.tableModel
    val checkBox = model.treeReader.find("d")!!
    val flow = model.treeReader.find("flow")!!
    val referenceB = NlComponentReference(flow, "b")
    val data = tableModel.createTransferable(checkBox)!!
    assertThat(data.isDataFlavorSupported(ItemTransferable.DESIGNER_FLAVOR)).isTrue()
    assertThat(tableModel.canInsert(flow, data)).isTrue()

    // Move the CheckBox from the linear layout to the Flow before the b reference (the CheckBox
    // itself should move to the ConstraintLayout)
    tableModel.insert(flow, data, before = referenceB, isMove = true, draggedFromTree = listOf(checkBox))
    UIUtil.dispatchAllInvocationEvents()

    assertThat(dumpTree(table.tree))
      .isEqualTo(
        """
        <android.support.constraint.ConstraintLayout>
          <TextView>
          <CheckBox>
          <Button>
          <Switch>
          <android.support.constraint.helper.Flow>
            @id/a
            @id/d
            @id/b
            @id/c
            @id/include
            @id/linear
          <include>
          <LinearLayout>
        """
          .trimIndent()
      )
  }

  @RunsInEdt
  @Test
  fun testMoveComponentWithinConstraintHelperDnD() {
    val content = createToolContent()
    val model = createFlowModel()
    val table = attach(content, model)
    val tableModel = table.tableModel
    val textView = model.treeReader.find("a")!!
    val flow = model.treeReader.find("flow")!!
    val referenceC = NlComponentReference(flow, "c")
    val data = tableModel.createTransferable(textView)!!
    assertThat(data.isDataFlavorSupported(ItemTransferable.DESIGNER_FLAVOR)).isTrue()
    assertThat(tableModel.canInsert(flow, data)).isTrue()

    // Move the TextView from the Flow before the c reference
    tableModel.insert(flow, data, before = referenceC, isMove = true, draggedFromTree = listOf(textView))
    UIUtil.dispatchAllInvocationEvents()

    assertThat(dumpTree(table.tree))
      .isEqualTo(
        """
        <android.support.constraint.ConstraintLayout>
          <Button>
          <TextView>
          <Switch>
          <android.support.constraint.helper.Flow>
            @id/b
            @id/a
            @id/c
            @id/include
            @id/linear
          <include>
          <LinearLayout>
            <CheckBox>
        """
          .trimIndent()
      )
  }

  @RunsInEdt
  @Test
  fun testMoveReferenceDnD() {
    val content = createToolContent()
    val model = createFlowModel()
    val table = attach(content, model)
    val tableModel = table.tableModel
    val flow = model.treeReader.find("flow")!!
    val referenceB = NlComponentReference(flow, "b")
    val referenceC = NlComponentReference(flow, "c")
    val data = tableModel.createTransferable(referenceC)!!
    assertThat(data.isDataFlavorSupported(ItemTransferable.DESIGNER_FLAVOR)).isTrue()
    assertThat(tableModel.canInsert(flow, data)).isTrue()

    // Move the "c" reference before the "b" reference
    tableModel.insert(flow, data, referenceB, isMove = true, draggedFromTree = listOf(referenceC))
    UIUtil.dispatchAllInvocationEvents()
    Thread.sleep(2000L)

    assertThat(dumpTree(table.tree))
      .isEqualTo(
        """
        <android.support.constraint.ConstraintLayout>
          <TextView>
          <Button>
          <Switch>
          <android.support.constraint.helper.Flow>
            @id/a
            @id/c
            @id/b
            @id/include
            @id/linear
          <include>
          <LinearLayout>
            <CheckBox>
        """
          .trimIndent()
      )
  }

  @RunsInEdt
  @Test
  fun testMoveFromPalette() {
    val content = createToolContent()
    val model = createFlowModel()
    val table = attach(content, model)
    val tableModel = table.tableModel
    val button = model.treeReader.find("b")!!
    val linear = model.treeReader.find("linear")!!
    val imageViewXml =
      """
      <ImageView
        android:src="@tools:sample/avatars"
        android:layout_width="wrap_content"
        android:layout_height="wrap_content" />
      """
        .trimIndent()
    val data = ItemTransferable(DnDTransferItem(DnDTransferComponent(IMAGE_VIEW, imageViewXml, 300, 300)))
    assertThat(data.isDataFlavorSupported(ItemTransferable.DESIGNER_FLAVOR)).isTrue()
    assertThat(tableModel.canInsert(linear, data)).isTrue()
    assertThat(tableModel.canInsert(button, data)).isFalse()

    UiInterceptors.register(
      object : UiInterceptor<ResourcePickerDialog>(ResourcePickerDialog::class.java) {
        override fun doIntercept(component: ResourcePickerDialog) {
          component.setPickedResourceNameInTests("@drawable/my_icon")
          component.close(DialogWrapper.OK_EXIT_CODE)
        }
      }
    )

    // Move the new ImageView to the linear layout
    tableModel.insert(linear, data, before = null, isMove = true, listOf())
    UIUtil.dispatchAllInvocationEvents()

    TreeUtil.expandAll(table.tree)
    assertThat(dumpTree(table.tree))
      .isEqualTo(
        """
        <android.support.constraint.ConstraintLayout>
          <TextView>
          <Button>
          <Switch>
          <android.support.constraint.helper.Flow>
            @id/a
            @id/b
            @id/c
            @id/include
            @id/linear
          <include>
          <LinearLayout>
            <CheckBox>
            <ImageView>
        """
          .trimIndent()
      )

    val inserted = model.treeReader.find { it.tagName == IMAGE_VIEW }
    assertThat(inserted?.getAttribute(ANDROID_URI, "src")).isEqualTo("@drawable/my_icon")
  }

  @RunsInEdt
  @Test
  fun testMoveFromPaletteWithNewDependency() {
    val content = createToolContent()
    val model = createFlowModel()
    val table = attach(content, model)
    val tableModel = table.tableModel
    val linear = model.treeReader.find("linear")!!
    val mapViewXml =
      """
      <com.google.android.gms.maps.MapView
          android:layout_width="wrap_content"
          android:layout_height="wrap_content"/>
      """
        .trimIndent()
    val data = ItemTransferable(DnDTransferItem(DnDTransferComponent(MAP_VIEW, mapViewXml, 300, 300)))
    assertThat(data.isDataFlavorSupported(ItemTransferable.DESIGNER_FLAVOR)).isTrue()
    val projectSystem = TestProjectSystem(projectRule.project, availableDependencies = GOOGLE_PLAY_SERVICES)
    projectSystem.useInTests()

    // Check dialog appearances:
    var dialogCount = 0
    var dialogMessage = ""
    TestDialogManager.setTestDialog {
      if (dialogCount > 0) error("Multiple dialogs shown")
      dialogCount++
      dialogMessage = it
      Messages.OK
    }

    // No dialog should appear here:
    assertThat(tableModel.canInsert(linear, data)).isTrue()
    assertThat(dialogCount).isEqualTo(0)

    // A dialog should be shown on the actual insert:
    tableModel.insert(linear, data, before = null, isMove = true, listOf())
    waitForCondition(10.seconds) {
      TreeUtil.expandAll(table.tree)
      dumpTree(table.tree).contains("<com.google.android.gms.maps.MapView>")
    }
    assertThat(dialogCount).isEqualTo(1)
    assertThat(dialogMessage)
      .isEqualTo(
        """
        This operation requires the library com.google.android.gms:play-services-maps.

        Would you like to add this now?
        """
          .trimIndent()
      )

    TreeUtil.expandAll(table.tree)
    assertThat(dumpTree(table.tree))
      .isEqualTo(
        """
        <android.support.constraint.ConstraintLayout>
          <TextView>
          <Button>
          <Switch>
          <android.support.constraint.helper.Flow>
            @id/a
            @id/b
            @id/c
            @id/include
            @id/linear
          <include>
          <LinearLayout>
            <CheckBox>
            <com.google.android.gms.maps.MapView>
        """
          .trimIndent()
      )
  }

  @RunsInEdt
  @Test
  fun testIssueBadge() {
    val issueService = projectRule.mockProjectService(IssuePanelService::class.java)
    val content = createToolContent()
    val model = createFlowModel()
    val surface = model.surface
    val textView = model.treeReader.find("a")!!
    val issues = surface.issueModel
    // JetBrains patch: attach before the issue arrives, so the badge has to follow the issue listener and not the first paint.
    val table = attach(content, model)
    val ui = FakeUi(table)
    val rect = table.getCellRect(1, 1, false)
    assertThat(table.getToolTipText(rect.midX, rect.midY)).isEmpty()
    val provider =
      object : IssueProvider() {
        override fun collectIssues(issueListBuilder: ImmutableCollection.Builder<Issue>) {
          issueListBuilder.add(TestIssue("Problem", source = NlComponentIssueSource(textView)))
        }
      }
    issues.addIssueProvider(provider)
    issues.updateErrorsList()
    UIUtil.dispatchAllInvocationEvents()
    ui.mouse.moveTo(rect.midX, rect.midY)
    assertThat(table.getToolTipText(rect.midX, rect.midY)).isEqualTo("<html>Problem<br>Click the badge for detail.</html>")
    assertPaintTakesNoLock(table)
    ui.mouse.click(rect.midX, rect.midY)
    verify(issueService).showIssueForComponent(surface, textView)

    issues.removeIssueProvider(provider)
    UIUtil.dispatchAllInvocationEvents()
    assertThat(table.getToolTipText(rect.midX, rect.midY)).isEmpty()
    assertPaintTakesNoLock(table)
  }

  // JetBrains patch: the presentation cache has to follow a view handler loaded after the tree was painted.
  @RunsInEdt
  @Test
  fun testViewHandlerLoadedAfterAttach() {
    val content = createToolContent()
    val model = createFlowModel()
    val textView = model.treeReader.find("a")!!
    val handlers = projectRule.mockProjectService(ViewHandlerManager::class.java)
    val handlerUpdates = argumentCaptor<Runnable>()
    whenever(handlers.getHandler(eq(textView), handlerUpdates.capture())).thenReturn(null)
    val table = attach(content, model)
    val rect = table.getCellRect(1, 0, false)
    assertThat(table.getToolTipText(rect.midX, rect.midY)).isEqualTo("<html>TextView<br/>a</html>")
    val update = handlerUpdates.lastValue
    val handler = mock<ViewHandler>()
    whenever(handler.getTitle(textView)).thenReturn("Loaded handler")
    whenever(handlers.getHandler(eq(textView), any())).thenReturn(handler)

    update.run()
    UIUtil.dispatchAllInvocationEvents()

    assertThat(table.getToolTipText(rect.midX, rect.midY)).isEqualTo("<html>Loaded handler<br/>a</html>")
    assertPaintTakesNoLock(table)
  }

  @RunsInEdt
  @Test
  fun testVisibilityBadge() {
    val content = createToolContent()
    val model = createFlowModel()
    val table = attach(content, model)
    val ui = FakeUi(table)
    val rect = table.getCellRect(1, 2, false)
    val textView = model.treeReader.find("a")!!
    ui.mouse.click(rect.midX, rect.midY)
    val balloon = popupRule.fakePopupFactory.getBalloon(0)
    Disposer.register(projectRule.testRootDisposable, balloon)
    val androidPanel = balloon.component.components.filterIsInstance<JPanel>().first()
    val toolsPanel = balloon.component.components.filterIsInstance<JPanel>().last()
    val androidButtons = androidPanel.components.filterIsInstance<JBLabel>()
    val toolsButtons = toolsPanel.components.filterIsInstance<JBLabel>()
    val expectedValues = listOf(null, "visible", "invisible", "gone")
    for (index in listOf(1, 2, 3, 0)) {
      val androidButton = androidButtons[index]
      val expectedValue = expectedValues[index]
      assertThat(androidButton.toolTipText).isEqualTo(expectedValue ?: "Remove attribute")
      checkPaint(androidButton, "android_${expectedValue ?: "clear"}_unset.png")
      balloon.hover(androidButton)
      checkPaint(androidButton, "android_${expectedValue ?: "clear"}_hover.png")
      balloon.click(androidButton)
      assertThat(textView.getAttribute(ANDROID_URI, ATTR_VISIBILITY)).isEqualTo(expectedValue)
      checkPaint(androidButton, "android_${expectedValue ?: "clear"}_set.png")
      assertThat(table.getToolTipText(rect.midX, rect.midY)).isEqualTo(expectedValue ?: "Visibility not set")
    }
    for (index in listOf(1, 2, 3, 0)) {
      val toolsButton = toolsButtons[index]
      val expectedValue = expectedValues[index]
      assertThat(toolsButton.toolTipText).isEqualTo(expectedValue ?: "Remove attribute")
      checkPaint(toolsButton, "tools_${expectedValue ?: "clear"}_unset.png")
      balloon.hover(toolsButton)
      checkPaint(toolsButton, "tools_${expectedValue ?: "clear"}_hover.png")
      balloon.click(toolsButton)
      assertThat(textView.getAttribute(TOOLS_URI, ATTR_VISIBILITY)).isEqualTo(expectedValue)
      checkPaint(toolsButton, "tools_${expectedValue ?: "clear"}_set.png")
      assertThat(table.getToolTipText(rect.midX, rect.midY)).isEqualTo(expectedValue ?: "Visibility not set")
    }
  }

  // JetBrains patch: the tree must paint without the read lock, see the presentation caches in NlComponentTreeDefinition.
  @RunsInEdt
  @Test
  fun testPaintTakesNoLock() {
    val content = createToolContent()
    val model = createFlowModel()
    val textView = model.treeReader.find("a")!!
    val issues = model.surface.issueModel
    issues.addIssueProvider(
      object : IssueProvider() {
        override fun collectIssues(issueListBuilder: ImmutableCollection.Builder<Issue>) {
          issueListBuilder.add(TestIssue("Problem", source = NlComponentIssueSource(textView)))
        }
      }
    )
    issues.updateErrorsList()
    // Before the first render no component has a render snapshot, so every attribute comes from the XML file.
    model.treeReader.flattenComponents().forEach { it.snapshot = null }
    val table = attach(content, model)
    TreeUtil.expandAll(table.tree)
    UIUtil.dispatchAllInvocationEvents()

    assertPaintTakesNoLock(table)
  }

  @RunsInEdt
  @Test
  fun testPaintTakesNoLockWhileSwitchingModels() {
    val content = createToolContent()
    val model = createFlowModel()
    val nextModel = createFlowModel("next_layout.xml")
    model.treeReader.flattenComponents().forEach { it.snapshot = null }
    nextModel.treeReader.flattenComponents().forEach { it.snapshot = null }
    val table = attach(content, model)
    val textView = model.treeReader.find("a")!!
    val nextTextView = nextModel.treeReader.find("a")!!

    content.setToolContext(nextModel.surface)

    assertThat(table.getValueAt(1, 0) === textView).isTrue()
    assertPaintTakesNoLock(table)

    UIUtil.dispatchAllInvocationEvents()

    assertThat(table.getValueAt(1, 0) === nextTextView).isTrue()
    assertPaintTakesNoLock(table)
  }

  private fun assertPaintTakesNoLock(table: TreeTableImpl) {
    val reported = mutableListOf<Throwable>()
    @Suppress("UndesirableClassUsage") val image = BufferedImage(table.width, table.height, BufferedImage.TYPE_INT_ARGB)
    // A test body holds the write-intent lock, under which a read action takes no lock. The IDE paints without it.
    ApplicationManager.getApplication().threadingSupport.releaseTheAcquiredWriteIntentLockThenExecuteActionAndTakeWriteIntentLockBack {
      ApplicationManagerEx.getApplicationEx().withLocksSoftlyProhibited("paint", { reported.add(it) }) {
        val graphics = image.createGraphics()
        try {
          table.paint(graphics)
        } finally {
          graphics.dispose()
        }
      }
    }
    assertThat(table.rowCount).isGreaterThan(1)
    assertThat(reported.map { it.stackTraceToString().take(1500) }).isEmpty()
  }

  private fun FakeBalloon.click(target: JComponent) {
    val rect = SwingUtilities.convertRectangle(target.parent, target.bounds, component)
    ui!!.mouse.click(rect.midX, rect.midY)
  }

  private fun FakeBalloon.hover(target: JComponent) {
    val rect = SwingUtilities.convertRectangle(target.parent, target.bounds, component)
    ui!!.mouse.moveTo(rect.midX, rect.midY)
  }

  private fun TreeTableImpl.getToolTipText(x: Int, y: Int): String? =
    getToolTipText(
      MouseEvent(this, MouseEvent.MOUSE_MOVED, TimeUnit.NANOSECONDS.toMillis(System.nanoTime()), 0, x, y, 0, false, MouseEvent.BUTTON1)
    )

  private fun checkPaint(
    aButton: JBLabel,
    expected: String,
    // For IntelliJ 2024.1 we are allowing a higher threshold to allow for the 2024.2 golden images
    // to be used. This can be removed after 2024.2 platform has been merged.
    diffThreshold: Double = if (ApplicationInfo.getInstance().build.baselineVersion == 241) 1.5 else DIFF_THRESHOLD,
  ) {
    @Suppress("UndesirableClassUsage") val image = BufferedImage(aButton.width, aButton.height, BufferedImage.TYPE_INT_ARGB)
    val graphics = image.createGraphics()
    aButton.paint(graphics)
    graphics.dispose()
    ImageDiffUtil.assertImageSimilar(testDataPath.resolve(expected), image, diffThreshold)
  }

  private fun dumpTree(tree: JTree): String {
    val builder = StringBuilder()
    val rows = tree.rowCount
    for (row in 0 until rows) {
      val path = tree.getPathForRow(row)
      builder.append("  ".repeat(path.pathCount - 1))
      when (val component = path.lastPathComponent) {
        is NlComponent -> builder.appendLine("<${component.tagName}>")
        is NlComponentReference -> builder.appendLine("@id/${component.id}")
        else -> error("unexpected element")
      }
    }
    return builder.toString().trim()
  }

  // JetBrains patch: a second layout file for testPaintTakesNoLockWhileSwitchingModels.
  private fun createFlowModel(fileName: String = "some_layout.xml"): SyncNlModel {
    val facet = AndroidFacet.getInstance(projectRule.module)!!
    return NlModelBuilderUtil.model(
        AndroidBuildTargetReference.gradleOnly(facet),
        projectRule.fixture,
        SdkConstants.FD_RES_LAYOUT,
        fileName,
        component(AndroidXConstants.CONSTRAINT_LAYOUT.defaultName())
          .withBounds(0, 0, 1000, 1000)
          .matchParentWidth()
          .matchParentHeight()
          .children(
            component(SdkConstants.TEXT_VIEW).withBounds(50, 100, 100, 100).id("@+id/a").width("100dp").height("100dp"),
            component(SdkConstants.BUTTON).withBounds(50, 200, 100, 100).id("@+id/b").width("100dp").height("100dp"),
            component(SdkConstants.SWITCH).withBounds(50, 300, 100, 100).id("@+id/c").width("100dp").height("100dp"),
            component(AndroidXConstants.CLASS_CONSTRAINT_LAYOUT_FLOW.defaultName())
              .withBounds(50, 100, 100, 500)
              .id("@+id/flow")
              .viewObjectClassName(AndroidXConstants.CLASS_CONSTRAINT_LAYOUT_HELPER.defaultName())
              .withAttribute(SdkConstants.ATTR_ORIENTATION, "vertical")
              .withAttribute(SdkConstants.AUTO_URI, SdkConstants.ATTR_LAYOUT_START_TO_START_OF, "parent")
              .withAttribute(SdkConstants.AUTO_URI, SdkConstants.ATTR_LAYOUT_END_TO_END_OF, "parent")
              .withAttribute(SdkConstants.AUTO_URI, SdkConstants.ATTR_LAYOUT_TOP_TO_TOP_OF, "parent")
              .withAttribute(SdkConstants.AUTO_URI, SdkConstants.CONSTRAINT_REFERENCED_IDS, "a,b,c,include,linear"),
            component(SdkConstants.VIEW_INCLUDE).id("@+id/include").withAttribute("layout", "@layout/other"),
            component(SdkConstants.LINEAR_LAYOUT)
              .withBounds(0, 500, 1000, 500)
              .id("@+id/linear")
              .matchParentWidth()
              .height("500dp")
              .withAttribute(SdkConstants.AUTO_URI, SdkConstants.ATTR_LAYOUT_START_TO_START_OF, "parent")
              .withAttribute(SdkConstants.AUTO_URI, SdkConstants.ATTR_LAYOUT_END_TO_END_OF, "parent")
              .withAttribute(SdkConstants.AUTO_URI, SdkConstants.ATTR_LAYOUT_BOTTOM_TO_BOTTOM_OF, "parent")
              .children(component(SdkConstants.CHECK_BOX).withBounds(0, 500, 100, 100).id("@+id/d").width("100dp").height("100dp")),
          ),
      )
      .build()
      .also {
        val manager = it.surface.getSceneManager(it) as? SyncLayoutlibSceneManager
        manager?.ignoreRenderRequests = true
        manager?.ignoreModelUpdateRequests = true
        val issueModel = IssueModel.createForTesting(projectRule.testRootDisposable, projectRule.project)
        whenever(it.surface.issueModel).thenReturn(issueModel)
      }
  }

  private fun attach(content: ToolContent<DesignSurface<*>>, model: SyncNlModel): TreeTableImpl {
    val surface = model.surface
    content.setToolContext(surface)
    val panel = content.component
    val table = content.focusedComponent as TreeTableImpl
    assertThat(SwingUtilities.isDescendingFrom(table, panel)).isTrue()
    table.setUI(HeadlessTableUI())
    table.tree.setUI(HeadlessTreeUI())
    table.bounds = Rectangle(0, 0, 400, 800)
    UIUtil.dispatchAllInvocationEvents()
    return table
  }

  private fun createToolContent(): ToolContent<DesignSurface<*>> {
    val definition = NlComponentTreeDefinition(projectRule.project, Side.LEFT, Split.TOP, AutoHide.DOCKED, isPassThroughQueue = true)
    return definition.factory.apply(projectRule.testRootDisposable)
  }

  private fun component(tag: String): ComponentDescriptor = ComponentDescriptor(tag)

  private val Rectangle.midX: Int
    get() = x + width / 2

  private val Rectangle.midY: Int
    get() = y + height / 2
}
