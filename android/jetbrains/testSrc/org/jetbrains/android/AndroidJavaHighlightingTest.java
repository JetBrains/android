package org.jetbrains.android;

import com.intellij.codeInspection.deadCode.UnusedDeclarationInspection;
import com.intellij.codeInspection.deadCode.UnusedDeclarationInspectionBase;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.UITestUtil;

public class AndroidJavaHighlightingTest extends AndroidTestCase {
  private static final String BASE_PATH = "/javaHighlighting/";

  @Override
  protected boolean runInDispatchThread() {
    return false;
  }

  @Override
  protected void setUp() throws Exception {
    UITestUtil.replaceIdeEventQueueSafely();
    EdtTestUtil.runInEdtAndWait(() -> super.setUp());
  }

  @Override
  protected void tearDown() throws Exception {
    EdtTestUtil.runInEdtAndWait(() -> super.tearDown());
  }

  public void testParcelable() throws Exception {
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.enableInspections(new UnusedDeclarationInspectionBase(true));
      final VirtualFile f = myFixture.copyFileToProject(BASE_PATH + getTestName(false) + ".java", "src/p1/p2/MyParcelable.java");
      myFixture.configureFromExistingVirtualFile(f);
    });
    myFixture.checkHighlighting(true, false, true);
  }

  public void testUnusedConstructors() throws Exception {
    EdtTestUtil.runInEdtAndWait(() -> {
      // Regression test for https://code.google.com/p/android/issues/detail?id=77054
      // Checks that various constructors are not marked as unused
      final UnusedDeclarationInspection inspection = new UnusedDeclarationInspection(true);
      myFixture.enableInspections(inspection);
      final VirtualFile f = myFixture.copyFileToProject(BASE_PATH + getTestName(false) + ".java", "src/p1/p2/UnusedConstructors.java");
      myFixture.configureFromExistingVirtualFile(f);
    });
    myFixture.checkHighlighting(true, false, true);
  }
}
