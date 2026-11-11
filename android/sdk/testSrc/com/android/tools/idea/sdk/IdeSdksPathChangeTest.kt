// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
// JetBrains patch (RIDER-140168): This test checks that the SDK path listeners run before the open-project check, which Rider needs.
// Keep this test and update it with the hook.
@file:Suppress("IO_FILE_USAGE")

package com.android.tools.idea.sdk

import com.intellij.facet.ProjectFacetManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.extensions.DefaultPluginDescriptor
import com.intellij.openapi.extensions.ExtensionDescriptor
import com.intellij.openapi.extensions.LoadingOrder
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.extensions.impl.ExtensionPointImpl
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.HeavyPlatformTestCase
import com.intellij.testFramework.replaceService
import com.intellij.testFramework.common.runAll
import org.jetbrains.android.facet.AndroidFacet
import org.jetbrains.android.facet.AndroidFacetProperties
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

class IdeSdksPathChangeTest : HeavyPlatformTestCase() {
  private lateinit var sdk: Path
  private lateinit var projectManager: ProjectManager
  private var previousSdk: Path? = null

  override fun setUp() {
    super.setUp()
    previousSdk = AndroidSdkPathStore.getInstance().androidSdkPath
    sdk = FileUtil.createTempDirectory("sdk-path-change", null).toPath()
    Files.createDirectory(sdk.resolve("platforms"))
    projectManager = mock(ProjectManager::class.java)
    `when`(projectManager.openProjects).thenReturn(emptyArray())
    ApplicationManager.getApplication().replaceService(ProjectManager::class.java, projectManager, testRootDisposable)
  }

  override fun tearDown() {
    runAll(
      { WriteAction.runAndWait<RuntimeException> { AndroidSdkPathStore.getInstance().androidSdkPath = previousSdk } },
      { FileUtil.delete(sdk.toFile()) },
      { super.tearDown() },
    )
  }

  fun testSdkWithoutPlatformTargetsNotifiesBeforeCheckingProjects() {
    val trace = mutableListOf<String>()
    val path = sdk.toFile()
    val listener = object : IdeSdks.AndroidSdkEventListener {
      override fun afterSdkPathChange(sdkPath: File) {
        assertEquals(path, sdkPath)
        assertEquals(sdk, AndroidSdkPathStore.getInstance().androidSdkPath)
        trace.add("global")
      }

      override fun afterSdkPathChange(sdkPath: File, project: Project) {
        trace.add("project")
      }
    }
    ExtensionTestUtil.maskExtensions(IdeSdks.AndroidSdkEventListener.EP_NAME, listOf(listener), testRootDisposable)
    recordOpenProjectChecks { trace.add("projects") }

    assertEmpty(WriteAction.computeAndWait<List<com.intellij.openapi.projectRoots.Sdk>, RuntimeException> {
      IdeSdks.getInstance().setAndroidSdkPath(path)
    })
    assertEquals(listOf("global", "projects"), trace)
  }

  fun testLegacyProjectCallbacksKeepTheirOrderAndFilter() {
    val trace = mutableListOf<String>()
    val first = modelProject("first", true)
    val second = modelProject("second", true)
    val plain = modelProject("plain", false)
    val manual = modelProject("manual", false)
    `when`(projectManager.openProjects).thenReturn(arrayOf(plain, first, manual, second))
    val listeners = listOf(recordingListener("one", trace), IdeSdks.AndroidSdkEventListener { sdkPath, project ->
        assertEquals(sdk.toFile(), sdkPath)
        trace.add("legacy:${project.name}")
    }, recordingListener("two", trace))
    ExtensionTestUtil.maskExtensions(IdeSdks.AndroidSdkEventListener.EP_NAME, listeners, testRootDisposable)

    WriteAction.runAndWait<RuntimeException> { IdeSdks.getInstance().setAndroidSdkPath(sdk.toFile()) }

    assertEquals(listOf("one:global", "two:global", "one:first", "legacy:first", "two:first",
                        "one:second", "legacy:second", "two:second"), trace)
  }

  fun testInvalidPathDoesNotNotify() {
    val trace = mutableListOf<String>()
    ExtensionTestUtil.maskExtensions(IdeSdks.AndroidSdkEventListener.EP_NAME,
                                     listOf(recordingListener("listener", trace)), testRootDisposable)
    WriteAction.runAndWait<RuntimeException> {
      assertEmpty(IdeSdks.getInstance().setAndroidSdkPath(sdk.resolve("missing").toFile()))
    }
    assertEmpty(trace)
    assertEquals(previousSdk, AndroidSdkPathStore.getInstance().androidSdkPath)
  }

  fun testListenerGetsTheResolvedPath() {
    val received = mutableListOf<File>()
    val listener = object : IdeSdks.AndroidSdkEventListener {
      override fun afterSdkPathChange(sdkPath: File) { received.add(sdkPath) }
      override fun afterSdkPathChange(sdkPath: File, project: Project) { fail("No projects are open") }
    }
    ExtensionTestUtil.maskExtensions(IdeSdks.AndroidSdkEventListener.EP_NAME, listOf(listener), testRootDisposable)
    val input = sdk.resolve("..").resolve(sdk.fileName).toFile()

    WriteAction.runAndWait<RuntimeException> { IdeSdks.getInstance().setAndroidSdkPath(input) }

    assertEquals(listOf(File(FileUtil.resolveShortWindowsName(input.path))), received)
  }

  fun testLegacyListenerInitializesBeforeTheOpenProjectCheck() {
    LazyLegacyListener.trace.clear()
    val point = IdeSdks.AndroidSdkEventListener.EP_NAME.point as ExtensionPointImpl<IdeSdks.AndroidSdkEventListener>
    val descriptor = ExtensionDescriptor::class.java.declaredConstructors.single()
      .newInstance(LazyLegacyListener::class.java.name, null, null, LoadingOrder.ANY, null, false) as ExtensionDescriptor
    point.registerExtensions(listOf(descriptor), DefaultPluginDescriptor(PluginId.getId("sdk-path-change-test"), javaClass.classLoader), null)
    try {
      assertEmpty(LazyLegacyListener.trace)
      recordOpenProjectChecks { LazyLegacyListener.trace.add("projects") }
      WriteAction.runAndWait<RuntimeException> { IdeSdks.getInstance().setAndroidSdkPath(sdk.toFile()) }
      assertEquals(listOf("init", "projects"), LazyLegacyListener.trace)
    }
    finally {
      runAll(
        {
          assertTrue(point.unregisterExtensions({ className, _ -> className != LazyLegacyListener::class.java.name }, true))
          assertFalse(point.extensionList.any { it is LazyLegacyListener })
        },
        { LazyLegacyListener.trace.clear() },
      )
    }
  }

  /**
   * Records only the calls of the test thread.
   * The platform calls `ProjectManager.getOpenProjects` also from pooled threads, for example in `FileBasedIndexImpl.SimpleFlusher`.
   * The SDK path code runs on the test thread.
   */
  private fun recordOpenProjectChecks(record: () -> Unit) {
    val testThread = Thread.currentThread()
    `when`(projectManager.openProjects).thenAnswer {
      if (Thread.currentThread() === testThread) record()
      emptyArray<Project>()
    }
  }

  private fun recordingListener(name: String, trace: MutableList<String>) = object : IdeSdks.AndroidSdkEventListener {
    override fun afterSdkPathChange(sdkPath: File) {
      assertEquals(sdk.toFile(), sdkPath)
      trace.add("$name:global")
    }

    override fun afterSdkPathChange(sdkPath: File, project: Project) {
      assertEquals(sdk.toFile(), sdkPath)
      trace.add("$name:${project.name}")
    }
  }

  private fun modelProject(name: String, requiresModel: Boolean): Project {
    val project = mock(Project::class.java)
    val manager = mock(ProjectFacetManager::class.java)
    val facet = mock(AndroidFacet::class.java)
    `when`(project.name).thenReturn(name)
    `when`(project.getService(ProjectFacetManager::class.java)).thenReturn(manager)
    `when`(manager.getFacets(AndroidFacet.ID)).thenReturn(listOf(facet))
    @Suppress("DEPRECATION")
    val properties = AndroidFacetProperties().apply { ALLOW_USER_CONFIGURATION = !requiresModel }
    `when`(facet.properties).thenReturn(properties)
    return project
  }

  class LazyLegacyListener : IdeSdks.AndroidSdkEventListener {
    companion object {
      val trace = mutableListOf<String>()
    }

    init { trace.add("init") }

    override fun afterSdkPathChange(sdkPath: File, project: Project) { trace.add("project") }
  }
}
