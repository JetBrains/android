/*
 * Copyright (C) 2024 The Android Open Source Project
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
package org.jetbrains.android.spellchecker

import com.google.common.truth.Truth.assertThat
import com.intellij.grazie.spellcheck.GrazieSpellCheckingInspection
import com.intellij.spellchecker.SpellCheckerSeveritiesProvider
import com.intellij.testFramework.UITestUtil
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.android.AndroidTestCase

class AndroidGradleSpellcheckingStrategyTest : AndroidTestCase() {
  override fun runInDispatchThread(): Boolean = false

  override fun setUp() {
    UITestUtil.replaceIdeEventQueueSafely()
    runInEdtAndWait { super.setUp() }
  }

  override fun tearDown() = runInEdtAndWait { super.tearDown() }
  fun testNoTypoInDependencyApplicationStatement() {
    myFixture.enableInspections(setOf(GrazieSpellCheckingInspection::class.java))
    val virtualFile =
      myFixture
        .addFileToProject(
          "build.gradle",
          // language=Groovy
          """
          dependencies {
            implementation 'com.example:xyzy:1.0'
          }
          """
            .trimIndent(),
        )
        .virtualFile
    myFixture.configureFromExistingVirtualFile(virtualFile)
    val typos = myFixture.doHighlighting(SpellCheckerSeveritiesProvider.TYPO)
    assertThat(typos).isEmpty()
  }

  fun testNoTypoInDependencyCallExpression() {
    myFixture.enableInspections(setOf(GrazieSpellCheckingInspection::class.java))
    val virtualFile =
      myFixture
        .addFileToProject(
          "build.gradle",
          // language=Groovy
          """
          dependencies {
            implementation('com.example:xyzy:1.0')
          }
          """
            .trimIndent(),
        )
        .virtualFile
    myFixture.configureFromExistingVirtualFile(virtualFile)
    val typos = myFixture.doHighlighting(SpellCheckerSeveritiesProvider.TYPO)
    assertThat(typos).isEmpty()
  }

  fun testTypoInPrintApplicationStatement() {
    myFixture.enableInspections(setOf(GrazieSpellCheckingInspection::class.java))
    val virtualFile =
      myFixture
        .addFileToProject(
          "build.gradle",
          // language=Groovy
          """
          dependencies {
            print 'com.example:xyzy:1.0'
          }
          """
            .trimIndent(),
        )
        .virtualFile
    myFixture.configureFromExistingVirtualFile(virtualFile)
    val typos = myFixture.doHighlighting(SpellCheckerSeveritiesProvider.TYPO)
    assertThat(typos).hasSize(1)
    assertThat(typos[0].description).isEqualTo("Typo: In word 'xyzy'")
  }

  fun testTypoInPrintCallExpression() {
    myFixture.enableInspections(setOf(GrazieSpellCheckingInspection::class.java))
    val virtualFile =
      myFixture
        .addFileToProject(
          "build.gradle",
          // language=Groovy
          """
          dependencies {
            print('com.example:xyzy:1.0')
          }
          """
            .trimIndent(),
        )
        .virtualFile
    myFixture.configureFromExistingVirtualFile(virtualFile)
    val typos = myFixture.doHighlighting(SpellCheckerSeveritiesProvider.TYPO)
    assertThat(typos).hasSize(1)
    assertThat(typos[0].description).isEqualTo("Typo: In word 'xyzy'")
  }
}
