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
package org.jetbrains.kotlin.android.intention

import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.android.compose.stubComposableAnnotation
import org.jetbrains.kotlin.android.KotlinTestUtils

class KotlinAndroidAddStringResourceTest : AbstractAndroidResourceIntentionTest() {
    fun testKotlinAndroidAddStringResource_composable_function() {
        runInEdtAndWait {
            myFixture.stubComposableAnnotation()
            myFixture.addFileToProject(
                "src/androidx/compose/ui/res/StringResources.kt",
                // language=kotlin
                """
                package androidx.compose.ui.res

                @Composable
                fun stringResource(id: Int): String = ""
                """
                    .trimIndent(),
            )
        }
        val fileName =
            KotlinTestUtils.navigationMetadata(
                "idea-android/testData/android/resourceIntention/kotlinAndroidAddStringResource/composableFunction/function.test"
            )
        doTest(fileName)
    }

    fun testKotlinAndroidAddStringResource_composable_lambda() {
        runInEdtAndWait {
            myFixture.stubComposableAnnotation()
            myFixture.addFileToProject(
                "src/androidx/compose/ui/res/StringResources.kt",
                // language=kotlin
                """
                package androidx.compose.ui.res

                @Composable
                fun stringResource(id: Int): String = ""
                """
                    .trimIndent(),
            )
        }
        val fileName =
            KotlinTestUtils.navigationMetadata(
                "idea-android/testData/android/resourceIntention/kotlinAndroidAddStringResource/composableLambda/function.test"
            )
        doTest(fileName)
    }
}
