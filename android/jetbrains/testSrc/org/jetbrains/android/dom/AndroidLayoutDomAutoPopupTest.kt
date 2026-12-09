package org.jetbrains.android.dom

import com.android.SdkConstants
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.editorActions.XmlTagNameSynchronizer
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.UITestUtil
import com.intellij.testFramework.fixtures.CompletionAutoPopupTester
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.ThrowableRunnable
import com.intellij.xml.XmlExtension

/**
 * Completion tests of layout XML files that type into an open lookup.
 *
 * The tests type off the EDT with the auto-popup test flag, so each restart of the completion is asynchronous.
 */
class AndroidLayoutDomAutoPopupTest : AndroidDomTestCase("dom/layout") {
  private lateinit var tester: CompletionAutoPopupTester

  override fun runInDispatchThread(): Boolean = false

  override fun runTestRunnable(testRunnable: ThrowableRunnable<Throwable>) = tester.runWithAutoPopupEnabled(testRunnable)

  override fun providesCustomManifest(): Boolean = true

  override fun setUp() {
    UITestUtil.replaceIdeEventQueueSafely() // See UsefulTestCase#runBare which should be the stack frame above this one.
    runInEdtAndWait {
      super.setUp()
      myFixture.copyFileToProject(SdkConstants.FN_ANDROID_MANIFEST_XML, SdkConstants.FN_ANDROID_MANIFEST_XML)
    }
    tester = CompletionAutoPopupTester(myFixture)
  }

  override fun tearDown() = runInEdtAndWait { super.tearDown() }

  override fun getPathToCopy(testFileName: String): String = "res/layout/$testFileName"

  fun testAttrReferences5() {
    doTestAttrReferenceCompletion("textAppear\n")
  }

  fun testAttrReferences6() {
    doTestAttrReferenceCompletion("myA\n")
  }

  fun testAttrReferences7() {
    doTestAttrReferenceCompletion("android:textAppear\n")
  }

  fun testAttrReferences8() {
    doTestAttrReferenceCompletion("attr\n")
  }

  fun testAttrReferences9() {
    doTestAttrReferenceCompletion("android:attr\n")
  }

  private fun doTestAttrReferenceCompletion(textToType: String) {
    runInEdtAndWait {
      copyFileToProject("attrReferences_attrs.xml", "res/values/attrReferences_attrs.xml")
      val file = copyFileToProject(getTestName(true) + ".xml")
      myFixture.configureFromExistingVirtualFile(file)
    }
    XmlTagNameSynchronizer.getInstance(project).createSynchronizerAndWait(myFixture.editor)
    runInEdtAndWait { myFixture.complete(CompletionType.BASIC) }
    tester.joinCompletion()
    typeWithPauses(textToType)
    runInEdtAndWait { myFixture.checkResultByFile(myTestFolder + '/' + getTestName(true) + "_after.xml") }
  }

  /**
   * Commits the document and computes the XML extension of the file before each typed character.
   * Lock-free typing runs in a forked timeline, and the computation of the XML extension takes locks.
   * Each typed character changes the PSI, so the XML extension is computed again before each character.
   * The commit makes sure that no later commit of the previous character drops the computed XML extension.
   */
  private fun typeWithPauses(textToType: String) {
    for (c in textToType) {
      runInEdtAndWait {
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        XmlExtension.getExtension(myFixture.file)
      }
      tester.typeWithPauses(c.toString())
    }
  }
}
