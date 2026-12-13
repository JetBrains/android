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
package com.android.tools.compose.intentions

import com.android.tools.compose.COMPOSABLE_ANNOTATION_FQ_NAME
import com.android.tools.compose.COMPOSE_UI_TOOLING_PREVIEW_PACKAGE
import com.android.tools.idea.testing.loadNewFile
import com.google.common.truth.Truth.assertThat
import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.codeInsight.intention.impl.ShowIntentionActionsHandler
import com.intellij.testFramework.UITestUtil
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.android.JavaCodeInsightFixtureAdtTestCase
import org.jetbrains.android.compose.stubComposableAnnotation
import org.jetbrains.android.compose.stubPreviewAnnotation

/** Test for [ComposeCreatePreviewActionK2] */
class ComposeCreatePreviewActionTest : JavaCodeInsightFixtureAdtTestCase() {
  override fun runInDispatchThread(): Boolean = false

  override fun setUp() {
    UITestUtil.replaceIdeEventQueueSafely()
    runInEdtAndWait {
      super.setUp()
      myFixture.stubComposableAnnotation()
      myFixture.stubPreviewAnnotation()
    }
  }

  override fun tearDown() = runInEdtAndWait { super.tearDown() }

  private fun executeCommandAction(action: IntentionAction) {
    // In K2, analysis APIs must be used out of write action. This rule is enforced to avoid
    // invalid analysis result. ShowIntentionActionsHandler.chooseActionAndInvoke(..) will
    // internally run `ComposeCreatePreviewActionK2::perform(..)` on a background thread
    // and update PSIs on EDT.
    runInEdtAndWait {
      ShowIntentionActionsHandler.chooseActionAndInvoke(myFixture.file, myFixture.editor, action, action.text)
    }
  }

  private fun loadNewFile(path: String, contents: String) {
    runInEdtAndWait { myFixture.loadNewFile(path, contents) }
  }

  fun testCursorAtAnnotation() {
    loadNewFile(
      "src/com/example/Test.kt",
      // language=kotlin
      """
      package com.example

      import $COMPOSABLE_ANNOTATION_FQ_NAME

      <caret>@Composable
      fun NewsStory() {
          Text("A day in Shark Fin Cove")
          Text("Davenport, California")
          Text("December 2018")
      }
      """
        .trimIndent(),
    )

    val action = myFixture.availableIntentions.find { it.familyName == "Create Preview" }
    assertThat(action).isNotNull()

    action?.let { executeCommandAction(it) } ?: error("Action is null")

    myFixture.checkResult(
      // language=kotlin
      """
      package com.example

      import $COMPOSABLE_ANNOTATION_FQ_NAME
      import $COMPOSE_UI_TOOLING_PREVIEW_PACKAGE.Preview

      @Preview
      @Composable
      fun NewsStory() {
          Text("A day in Shark Fin Cove")
          Text("Davenport, California")
          Text("December 2018")
      }
    """
        .trimIndent()
    )
  }

  fun testCursorAtWhitespace() {
    // Only K2 supports ComposeCreatePreviewAction for the cursor right after @Composable.

    loadNewFile(
      "src/com/example/Test.kt",
      // language=kotlin
      """
      package com.example

      import $COMPOSABLE_ANNOTATION_FQ_NAME

      @Composable<caret>
      fun NewsStory() {
          Text("A day in Shark Fin Cove")
          Text("Davenport, California")
          Text("December 2018")
      }
      """
        .trimIndent(),
    )

    val action = myFixture.availableIntentions.find { it.familyName == "Create Preview" }
    assertThat(action).isNotNull()

    action?.let { executeCommandAction(it) } ?: error("Action is null")

    myFixture.checkResult(
      // language=kotlin
      """
      package com.example

      import $COMPOSABLE_ANNOTATION_FQ_NAME
      import $COMPOSE_UI_TOOLING_PREVIEW_PACKAGE.Preview

      @Preview
      @Composable
      fun NewsStory() {
          Text("A day in Shark Fin Cove")
          Text("Davenport, California")
          Text("December 2018")
      }
    """
        .trimIndent()
    )
  }

  fun testSelection() {
    loadNewFile(
      "src/com/example/Test.kt",
      // language=kotlin
      """
      package com.example

      import $COMPOSABLE_ANNOTATION_FQ_NAME
      <caret><selection>
      @Composable
      fun NewsStory() {
          Text("A day in Shark Fin Cove")
          Text("Davenport, California")
          Text("December 2018")
      }

      </selection>
      """
        .trimIndent(),
    )

    var action = myFixture.availableIntentions.find { it.familyName == "Create Preview" }
    assertThat(action).isNotNull()

    action?.let { executeCommandAction(it) } ?: error("Action is null")

    myFixture.checkResult(
      // language=kotlin
      """
      package com.example

      import $COMPOSABLE_ANNOTATION_FQ_NAME
      import $COMPOSE_UI_TOOLING_PREVIEW_PACKAGE.Preview

      @Preview
      @Composable
      fun NewsStory() {
          Text("A day in Shark Fin Cove")
          Text("Davenport, California")
          Text("December 2018")
      }


    """
        .trimIndent()
    )

    loadNewFile(
      "src/com/example/Test2.kt",
      // language=kotlin
      """
      package com.example

      import $COMPOSABLE_ANNOTATION_FQ_NAME
      <caret>

      <selection>
      @Composable
      fun NewsStory2() {
          Text("A day in Shark Fin Cove")
          Text("Davenport, California")
          Text("December 2018")
      }

      </selection>
      """
        .trimIndent(),
    )

    action = myFixture.availableIntentions.find { it.familyName == "Create Preview" }
    assertThat(action).isNotNull()

    action?.let { executeCommandAction(it) } ?: error("Action is null")

    myFixture.checkResult(
      // language=kotlin
      """
      package com.example

      import $COMPOSABLE_ANNOTATION_FQ_NAME
      import $COMPOSE_UI_TOOLING_PREVIEW_PACKAGE.Preview


      @Preview
      @Composable
      fun NewsStory2() {
          Text("A day in Shark Fin Cove")
          Text("Davenport, California")
          Text("December 2018")
      }


    """
        .trimIndent()
    )
  }

  fun testPartialSelection() {
    // Only K2 supports ComposeCreatePreviewAction for the partially selected composable function.

    loadNewFile(
      "src/com/example/Test.kt",
      // language=kotlin
      """
      package com.example

      import $COMPOSABLE_ANNOTATION_FQ_NAME

      @Composable
      fun NewsStory() {<caret><selection>
          Text("A day in Shark Fin Cove")
          Text("Davenport, California")
          Text("December 2018")
      }

      </selection>
      """
        .trimIndent(),
    )

    var action = myFixture.availableIntentions.find { it.familyName == "Create Preview" }
    assertThat(action).isNotNull()

    action?.let { executeCommandAction(it) } ?: error("Action is null")

    myFixture.checkResult(
      // language=kotlin
      """
      package com.example

      import $COMPOSABLE_ANNOTATION_FQ_NAME
      import $COMPOSE_UI_TOOLING_PREVIEW_PACKAGE.Preview

      @Preview
      @Composable
      fun NewsStory() {
          Text("A day in Shark Fin Cove")
          Text("Davenport, California")
          Text("December 2018")
      }


    """
        .trimIndent()
    )

    loadNewFile(
      "src/com/example/Test2.kt",
      // language=kotlin
      """
      package com.example

      import $COMPOSABLE_ANNOTATION_FQ_NAME
      <caret>

      <selection>
      @Composable
      fun NewsStory2() {
          Text("A day in Shark Fin Cove")
          Text("Davenport, California")
          Text("December 2018")
      }

      </selection>
      """
        .trimIndent(),
    )

    action = myFixture.availableIntentions.find { it.familyName == "Create Preview" }
    assertThat(action).isNotNull()

    action?.let { executeCommandAction(it) } ?: error("Action is null")

    myFixture.checkResult(
      // language=kotlin
      """
      package com.example

      import $COMPOSABLE_ANNOTATION_FQ_NAME
      import $COMPOSE_UI_TOOLING_PREVIEW_PACKAGE.Preview


      @Preview
      @Composable
      fun NewsStory2() {
          Text("A day in Shark Fin Cove")
          Text("Davenport, California")
          Text("December 2018")
      }


    """
        .trimIndent()
    )
  }
}
