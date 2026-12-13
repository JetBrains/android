/*
 * Copyright 2010-2017 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.jetbrains.kotlin.android.annotator

import com.android.tools.idea.ui.resourcemanager.rendering.MultipleColorIcon
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.UITestUtil
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.PathUtil
import com.intellij.util.ui.ColorIcon
import java.awt.Color
import java.io.File
import javax.swing.ImageIcon
import junit.framework.TestCase
import org.jetbrains.kotlin.android.ConfigLibraryUtil
import org.jetbrains.kotlin.android.InTextDirectivesUtils
import org.jetbrains.kotlin.android.KotlinAndroidTestCase

abstract class AbstractAndroidGutterIconTest : KotlinAndroidTestCase() {

    override fun runInDispatchThread(): Boolean = false

    override fun setUp() {
        UITestUtil.replaceIdeEventQueueSafely()
        runInEdtAndWait { super.setUp() }
    }

    override fun tearDown() = runInEdtAndWait { super.tearDown() }

    fun doTest(path: String) {
        val testFileText = FileUtil.loadFile(File(testDataPath, path))
        val withRuntime = InTextDirectivesUtils.isDirectiveDefined(testFileText, "// WITH_RUNTIME")

        try {
            val drawable = InTextDirectivesUtils.isDirectiveDefined(testFileText, "// DRAWABLE")
            val color =
                InTextDirectivesUtils.findListWithPrefixes(testFileText, "// COLOR: ")
                    .takeIf { it.isNotEmpty() }
                    ?.let {
                        val components = it.map { it.toInt(16) }
                        Color(components[0], components[1], components[2])
                    }
            runInEdtAndWait {
                if (withRuntime) {
                    ConfigLibraryUtil.configureKotlinRuntime(myFixture.module)
                }
                copyResourceDirectoryForTest(path)
                val sourceFile = myFixture.copyFileToProject(path, "src/${PathUtil.getFileName(path)}")
                myFixture.configureFromExistingVirtualFile(sourceFile)
            }

            val gutters = myFixture.findGuttersAtCaret()
            val gutter = runInEdtAndGet {
                gutters.find {
                    when {
                        drawable -> it.icon is ImageIcon
                        color != null -> {
                            when (val icon = it.icon) {
                                is ColorIcon -> icon.iconColor == color
                                is MultipleColorIcon -> icon.colors[0] == color
                                else -> false
                            }
                        }
                        else -> true
                    }
                }

            }
            TestCase.assertNotNull(gutter)
        } finally {
            if (withRuntime) {
                runInEdtAndWait { ConfigLibraryUtil.unConfigureKotlinRuntime(myFixture.module) }
            }
        }
    }

    companion object {
        private val COM_MYAPP_PACKAGE_PATH: String = "com/myapp/"
    }
}
