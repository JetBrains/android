// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
// JetBrains patch (RIDER-140168): This test checks that the annotations JAR comes from the owning plugin path, which Rider needs.
// Keep this test and update it with the hook.
package com.android.tools.idea.startup

import com.android.prefs.AndroidLocationsSingleton
import com.android.repository.Revision
import com.android.repository.api.LocalPackage
import com.android.repository.impl.meta.TypeDetails
import com.android.sdklib.repository.AndroidSdkHandler
import com.android.tools.idea.testing.AndroidProjectRule
import com.android.tools.idea.util.StudioPathManager
import com.intellij.ide.plugins.PluginManager
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.projectRoots.SdkModificator
import com.intellij.openapi.roots.AnnotationOrderRootType
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.VirtualFileSystem
import com.intellij.testFramework.LoggedErrorProcessor
import java.nio.file.Path
import org.jetbrains.android.sdk.AndroidSdkAdditionalData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.mockito.Mockito
import org.mockito.Mockito.CALLS_REAL_METHODS
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever

class ExternalAnnotationsSupportTest {
  @Rule @JvmField val projectRule = AndroidProjectRule.inMemory()
  @Rule @JvmField val temporaryFolder = TemporaryFolder()

  @Test
  fun owningPluginPrecedesLegacyRelease() = withLocations { locations ->
    locations.owner()
    locations.jar(locations.pluginJar)
    ExternalAnnotationsSupport.attachJdkAnnotations(locations.modificator)
    verify(locations.files, never()).findFileByUrl(locations.legacyJar)
    locations.assertAttached()
  }

  @Test
  fun missingDescriptorUsesLegacyRelease() = withLocations { locations ->
    locations.jar(locations.legacyJar)
    ExternalAnnotationsSupport.attachJdkAnnotations(locations.modificator)
    locations.assertAttached()
  }

  @Test
  fun missingPluginJarUsesLegacyRelease() = withLocations { locations ->
    locations.owner()
    locations.jar(locations.legacyJar)
    ExternalAnnotationsSupport.attachJdkAnnotations(locations.modificator)
    val order = Mockito.inOrder(locations.files)
    order.verify(locations.files).findFileByUrl(locations.pluginJar)
    order.verify(locations.files).findFileByUrl(locations.legacyJar)
    locations.assertAttached()
  }

  @Test
  fun ideaSourcesUseAndroidDirectory() = withLocations { locations ->
    whenever(locations.local.findFileByPath("${locations.home}/android/android/annotations")).thenReturn(locations.root)
    ExternalAnnotationsSupport.attachJdkAnnotations(locations.modificator)
    locations.assertAttached()
  }

  @Test
  fun ultimateSourcesUseCommunityDirectory() = withLocations { locations ->
    whenever(locations.local.findFileByPath("${locations.home}/community/android/android/annotations")).thenReturn(locations.root)
    ExternalAnnotationsSupport.attachJdkAnnotations(locations.modificator)
    val order = Mockito.inOrder(locations.local)
    order.verify(locations.local).findFileByPath("${locations.home}/android/android/annotations")
    order.verify(locations.local).findFileByPath("${locations.home}/community/android/android/annotations")
    locations.assertAttached()
  }

  @Test
  fun studioSourcesPrecedeIdeaSources() = withLocations(studioSources = true) { locations ->
    val annotations = locations.home.resolve("tools/adt/idea/android/annotations")
    whenever(locations.local.findFileByPath(annotations.toString())).thenReturn(locations.root)
    ExternalAnnotationsSupport.attachJdkAnnotations(locations.modificator)
    verify(locations.local, never()).findFileByPath("${locations.home}/android/android/annotations")
    locations.assertAttached()
  }

  @Test
  fun api29PrefersSdkAnnotations() = checkSdk(apiLevel = 29, revision = 1, hasSdkJar = true, expectsSdk = true)

  @Test
  fun api28Revision5PrefersSdkAnnotations() = checkSdk(apiLevel = 28, revision = 5, hasSdkJar = true, expectsSdk = true)

  @Test
  fun api28Revision4UsesPluginAnnotations() = checkSdk(apiLevel = 28, revision = 4, hasSdkJar = true, expectsSdk = false)

  @Test
  fun missingSdkAnnotationsUsePluginAnnotations() = checkSdk(apiLevel = 29, revision = 1, hasSdkJar = false, expectsSdk = false)

  @Test
  fun repeatedAttachmentKeepsOneRoot() = withLocations { locations ->
    locations.owner()
    locations.jar(locations.pluginJar)
    repeat(2) { ExternalAnnotationsSupport.attachJdkAnnotations(locations.modificator) }
    locations.assertAttached()
    verify(locations.modificator, Mockito.times(2)).removeRoot(locations.root, AnnotationOrderRootType.getInstance())
    verify(locations.modificator, Mockito.times(2)).addRoot(locations.root, AnnotationOrderRootType.getInstance())
  }

  @Test
  fun missingAnnotationsKeepLegacyError() = withLocations { locations ->
    locations.owner()
    val errors = ArrayList<String>()
    LoggedErrorProcessor.executeWith<RuntimeException>(object : LoggedErrorProcessor() {
      override fun processError(category: String, message: String, details: Array<out String>, t: Throwable?): Set<Action> {
        errors.add(message)
        return Action.NONE
      }
    }) {
      ExternalAnnotationsSupport.attachJdkAnnotations(locations.modificator)
    }
    assertEquals(listOf("jdk annotations not found in: ${locations.home}/plugins/android/lib/resources/androidAnnotations.jar"), errors)
    assertTrue(locations.roots.isEmpty())
    verify(locations.modificator, never()).addRoot(any<VirtualFile>(), any<OrderRootType>())
  }

  private fun checkSdk(apiLevel: Int, revision: Int, hasSdkJar: Boolean, expectsSdk: Boolean) = withLocations { locations ->
    locations.owner()
    locations.jar(locations.pluginJar)
    val additionalData = mock(AndroidSdkAdditionalData::class.java)
    whenever(additionalData.buildTargetHashString).thenReturn("android-$apiLevel")
    whenever(locations.modificator.sdkAdditionalData).thenReturn(additionalData)
    whenever(locations.modificator.homePath).thenReturn(locations.home.toString())
    val info = mock(LocalPackage::class.java)
    val details = AndroidSdkHandler.repositoryModule.createLatestFactory().createPlatformDetailsType()
    details.apiLevel = apiLevel
    whenever(info.typeDetails).thenReturn(details as TypeDetails)
    whenever(info.version).thenReturn(Revision(revision))
    whenever(info.location).thenReturn(locations.home.resolve("platforms/android-$apiLevel"))
    val sdkJar = "jar://${info.location}/data/annotations.zip!/"
    if (hasSdkJar) locations.jar(sdkJar)
    val handler = mock(AndroidSdkHandler::class.java)
    whenever(handler.getLocalPackage(any(), any())).thenReturn(info)
    val getInstance = AndroidSdkHandler::class.java.methods.single {
      it.name == "getInstance" && java.lang.reflect.Modifier.isStatic(it.modifiers) && it.parameterCount == 2
    }
    mockStatic(AndroidSdkHandler::class.java).use { handlers ->
      handlers.`when`<AndroidSdkHandler> { getInstance.invoke(null, AndroidLocationsSingleton, locations.home) }.thenReturn(handler)
      ExternalAnnotationsSupport.attachJdkAnnotations(locations.modificator)
      if (expectsSdk) verify(locations.files, never()).findFileByUrl(locations.pluginJar)
      else verify(locations.files).findFileByUrl(locations.pluginJar)
      locations.assertAttached()
    }
  }

  private fun withLocations(studioSources: Boolean = false, action: (Locations) -> Unit) {
    val locations = Locations(temporaryFolder.newFolder().toPath())
    mockStatic(PathManager::class.java, CALLS_REAL_METHODS).use { paths ->
      paths.`when`<String> { PathManager.getHomePath() }.thenReturn(locations.home.toString())
      mockStatic(VirtualFileManager::class.java).use { managers ->
        managers.`when`<VirtualFileManager> { VirtualFileManager.getInstance() }.thenReturn(locations.files)
        mockStatic(StandardFileSystems::class.java).use { systems ->
          systems.`when`<VirtualFileSystem> { StandardFileSystems.local() }.thenReturn(locations.local)
          mockStatic(PluginManager::class.java).use { plugins ->
            locations.owner = {
              val descriptor = mock(PluginDescriptor::class.java)
              whenever(descriptor.pluginPath).thenReturn(locations.home.resolve("external-plugin"))
              plugins.`when`<PluginDescriptor> { PluginManager.getPluginByClass(ExternalAnnotationsSupport::class.java) }
                .thenReturn(descriptor)
            }
            mockStatic(StudioPathManager::class.java).use { studio ->
              studio.`when`<Boolean> { StudioPathManager.isRunningFromSources() }.thenReturn(studioSources)
              studio.`when`<Path> { StudioPathManager.resolvePathFromSourcesRoot("tools/adt/idea/android/annotations") }
                .thenReturn(locations.home.resolve("tools/adt/idea/android/annotations"))
              action(locations)
            }
          }
        }
      }
    }
  }

  private class Locations(val home: Path) {
    val files: VirtualFileManager = mock(VirtualFileManager::class.java)
    val local: VirtualFileSystem = mock(VirtualFileSystem::class.java)
    val modificator: SdkModificator = mock(SdkModificator::class.java)
    val root: VirtualFile = mock(VirtualFile::class.java)
    val roots = LinkedHashSet<VirtualFile>()
    val pluginJar = "jar://$home/external-plugin/lib/resources/androidAnnotations.jar!/"
    val legacyJar = "jar://$home/plugins/android/resources/androidAnnotations.jar!/"
    lateinit var owner: () -> Unit

    init {
      Mockito.doAnswer { roots.remove(it.getArgument(0)); null }
        .`when`(modificator).removeRoot(any<VirtualFile>(), any<OrderRootType>())
      Mockito.doAnswer { roots.add(it.getArgument(0)); null }
        .`when`(modificator).addRoot(any<VirtualFile>(), any<OrderRootType>())
    }

    fun jar(url: String) {
      whenever(files.findFileByUrl(url)).thenReturn(root)
    }

    fun assertAttached() {
      assertEquals(setOf(root), roots)
      verify(modificator, Mockito.atLeastOnce()).addRoot(root, AnnotationOrderRootType.getInstance())
    }
  }
}
