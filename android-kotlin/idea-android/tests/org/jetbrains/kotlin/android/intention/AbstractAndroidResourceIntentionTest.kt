/*
 * Copyright 2010-2016 JetBrains s.r.o.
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

package org.jetbrains.kotlin.android.intention

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.UITestUtil
import com.intellij.testFramework.runInEdtAndWait
import java.io.File
import junit.framework.TestCase
import org.jetbrains.kotlin.android.KotlinAndroidTestCase

abstract class AbstractAndroidResourceIntentionTest : KotlinAndroidTestCase() {

    override fun runInDispatchThread(): Boolean = false

    override fun setUp() {
        UITestUtil.replaceIdeEventQueueSafely()
        runInEdtAndWait { super.setUp() }
    }

    override fun tearDown() = runInEdtAndWait { super.tearDown() }

    fun doTest(path: String) {
        val configFile = File(testDataPath, path)
        val testDataPath = configFile.parent

        val config = JsonParser.parseString(FileUtil.loadFile(configFile, true)) as JsonObject

        val intentionClass = if (config.has("intentionClass")) config.getString("intentionClass") else null
        val intentionText = if (config.has("intentionText")) config.getString("intentionText") else null
        val isApplicableExpected = if (config.has("isApplicable")) config.get("isApplicable").asBoolean else true
        val resDirectory = if (config.has("resDirectory")) config.get("resDirectory").asString else null

        runInEdtAndWait {
            myFixture.testDataPath = testDataPath
            if (resDirectory != null) {
                myFixture.copyDirectoryToProject(resDirectory, "res")
            } else if (File("$testDataPath/res").isDirectory) {
                myFixture.copyDirectoryToProject("res", "res")
            }
            val sourceFile = myFixture.copyFileToProject("main.kt", "src/main.kt")
            myFixture.configureFromExistingVirtualFile(sourceFile)
        }

        val intentionAction: IntentionAction?
        if (intentionClass != null) {
            intentionAction = Class.forName(intentionClass).newInstance() as IntentionAction
        } else if (intentionText != null) {
            intentionAction = myFixture.getAvailableIntention(intentionText)
            if (intentionAction != null && !isApplicableExpected) {
                TestCase.fail("Intention action should not be available")
            }
        } else {
            intentionAction = null
        }

        if (intentionAction == null) {
            if (isApplicableExpected) {
                TestCase.fail("Couldn't find intention action")
            }
            return
        }

        runInEdtAndWait {
            TestCase.assertEquals(isApplicableExpected, intentionAction.isAvailable(myFixture.project, myFixture.editor, myFixture.file))
            if (isApplicableExpected) {
                myFixture.launchAction(intentionAction)
                FileDocumentManager.getInstance().saveAllDocuments()
                val expected = getExpectedDirectoryName()
                myFixture.checkResultByFile("/${expected}/main.kt")
                assertResourcesEqual("${testDataPath}/${expected}/res")
            }
        }
    }

    private fun getExpectedDirectoryName(): String {
        val baseExpectedDirectory = "expected"
        val suffix = "k2"

        return if (File("${myFixture.testDataPath}/${baseExpectedDirectory}.${suffix}").isDirectory) {
            "${baseExpectedDirectory}.${suffix}"
        } else {
            baseExpectedDirectory
        }
    }

    private fun assertResourcesEqual(expectedPath: String) {
        PlatformTestUtil.assertDirectoriesEqual(StandardFileSystems.local().findFileByPath(expectedPath)!!, getResourceDirectory()!!)
    }

    private fun getResourceDirectory() = StandardFileSystems.local().findFileByPath(myFixture.tempDirPath + "/res")

    // Originally from jsonUtils.kt
    private fun JsonObject.getString(name: String): String {
        return this[name]?.asString ?: throw IllegalStateException("Member with name '$name' is expected in '$this'")
    }
}
