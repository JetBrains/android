/*
 * Copyright (C) 2023 The Android Open Source Project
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
@file:JvmName("ModuleClassLoaderUtil")

package org.jetbrains.android.uipreview

import com.android.annotations.concurrency.GuardedBy
import com.android.tools.idea.editors.fast.FastPreviewManager
import com.android.tools.idea.rendering.BuildTargetReference
import com.android.tools.idea.rendering.classloading.loaders.ClassBinaryCacheLoader
import com.android.tools.idea.rendering.classloading.loaders.FakeNavigationEventDispatcherOwnerLoader
import com.android.tools.idea.rendering.classloading.loaders.FakeSavedStateRegistryLoader
import com.android.tools.idea.rendering.classloading.loaders.MultiLoaderWithAffinity
import com.android.tools.idea.rendering.classloading.loaders.RecyclerViewAdapterLoader
import com.android.tools.idea.rendering.tokens.BuildSystemFilePreviewServices.Companion.getBuildSystemFilePreviewServices
import com.android.tools.rendering.classloading.ClassBinaryCache
import com.android.tools.rendering.classloading.ClassLoaderOverlays
import com.android.tools.rendering.classloading.ClassTransform
import com.android.tools.rendering.classloading.ModuleClassLoaderDiagnosticsWrite
import com.android.tools.rendering.classloading.PseudoClassLocatorForLoader
import com.android.tools.rendering.classloading.loaders.AsmTransformingLoader
import com.android.tools.rendering.classloading.loaders.CachingClassLoaderLoader
import com.android.tools.rendering.classloading.loaders.ClassLoaderLoader
import com.android.tools.rendering.classloading.loaders.DelegatingClassLoader
import com.android.tools.rendering.classloading.loaders.ListeningLoader
import com.android.tools.rendering.classloading.loaders.MultiLoader
import com.android.tools.rendering.classloading.loaders.NameRemapperLoader
import com.android.utils.cache.ChangeTracker
import com.android.utils.cache.ChangeTrackerCachedValue
import com.intellij.openapi.Disposable
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.ModificationTracker
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.util.io.URLUtil
import com.intellij.util.lang.UrlClassLoader
import org.jetbrains.org.objectweb.asm.ClassWriter
import java.io.File
import java.lang.ref.WeakReference
import java.net.URI
import java.net.URL
import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections
import java.util.Enumeration
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.runBlocking
import org.jetbrains.android.sdk.StudioEmbeddedRenderTarget
import org.jetbrains.annotations.VisibleForTesting

private val ourLoaderCachePool = UrlClassLoader.createCachePool()

@JvmOverloads
@VisibleForTesting
fun createUrlClassLoader(paths: List<Path>, allowLock: Boolean = !SystemInfo.isWindows): UrlClassLoader {
  return UrlClassLoader.build().files(paths).useCache(ourLoaderCachePool) { true }.allowLock(allowLock).get()
}

private val additionalLibraries: List<Path>
  get() {
    val layoutlibDistributionPath =
      StudioEmbeddedRenderTarget.ourEmbeddedLayoutlibPath ?: return emptyList() // Error is already logged by getEmbeddedLayoutLibPath
    val relativeCoroutineLibPath = FileUtil.toSystemIndependentName("data/layoutlib-extensions.jar")
    return arrayListOf(File(layoutlibDistributionPath, relativeCoroutineLibPath).toPath())
  }

val BuildTargetReference.externalLibraries: List<Path>
  get() = additionalLibraries + this.getBuildSystemFilePreviewServices().getRenderingServices(this).externalLibraries

private fun computeLibraryIdentities(libraries: Iterable<Path>): Map<String, String> = libraries.associate { path ->
  val libraryPath = FileUtil.toSystemIndependentName(path.toString())
  // A library that cannot be read is given a fixed identity: it would fail to load classes anyway.
  val modificationTime = runCatching { Files.getLastModifiedTime(path).toMillis() }.getOrDefault(-1L)
  libraryPath to "$libraryPath@$modificationTime"
}

/**
 * Package name used to "re-package" certain classes that would conflict with the ones in the Studio class loader. This applies to all
 * packages defined in [StudioModuleClassLoader.PACKAGES_TO_RENAME].
 */
internal const val INTERNAL_PACKAGE = "_layoutlib_._internal_."

/**
 * Method uses to remap type names using [StudioModuleClassLoader.INTERNAL_PACKAGE] as prefix to its original name so they original class
 * can be loaded from the file system correctly.
 */
private fun onDiskClassNameLookup(name: String): String = StringUtil.trimStart(name, INTERNAL_PACKAGE)

/**
 * [DelegatingClassLoader.Loader] providing the implementation to load classes from a project. This loader can load user defined classes
 * from the given [BuildTargetReference] and classes from the libraries that the [BuildTargetReference] depends on.
 *
 * The [projectSystemLoader] provides a [CachingClassLoaderLoader] responsible to load classes from the user defined classes.
 *
 * The transformation for the user defined classes are given in [projectTransforms] while the ones to apply to the classes coming from
 * libraries are given in [nonProjectTransforms].
 *
 * The [binaryCache] provides a cache where the transformed classes from the libraries are reused. The cache can be shared across multiple
 * [ModuleClassLoaderImpl] to benefit from sharing the classes already loaded.
 *
 * The passed [ModuleClassLoaderDiagnosticsWrite] will be used to report class rewrites.
 */
internal class ModuleClassLoaderImpl(
  buildTargetReference: BuildTargetReference,
  private val projectSystemLoader: CachingClassLoaderLoader,
  private val parentClassLoader: ClassLoader?,
  val projectTransforms: ClassTransform,
  val nonProjectTransforms: ClassTransform,
  private val binaryCache: ClassBinaryCache,
  private val diagnostics: ModuleClassLoaderDiagnosticsWrite,
) : DelegatingClassLoader.Loader, Disposable {
  private val loader: DelegatingClassLoader.Loader
  private val parentLoader = parentClassLoader?.let { ClassLoaderLoader(it) }

  private val onClassRewrite = { fqcn: String, timeNs: Long, size: Int ->
    diagnostics.classRewritten(fqcn, size, timeNs)
  }

  private val _projectLoadedClassNames: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())
  private val _nonProjectLoadedClassNames: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())

  private val logger = Logger.getInstance(ModuleClassLoaderImpl::class.java)

  /**
   * TODO(b/445923198): delete timestamp variable once lifecycle race condition is fixed. Timestamp when [dispose] was first called, or null
   *   if [dispose] has not been called yet. This is used to avoid logging many warnings due to an existing race condition. See [loadClass]
   *   for more details.
   */
  private var disposalTimestampMillis: Long? = null
  private val isDisposed
    get() = disposalTimestampMillis != null

  /**
   * List of libraries used in this [ModuleClassLoaderImpl]. For common source sets, external libraries required for rendering the preview
   * might come from the Android counterpart. Hence, we are adding them here.
   */
  val externalLibraries = buildTargetReference.externalLibraries

  /** Class loader for classes and resources contained in [externalLibraries]. */
  private val externalLibrariesClassLoader = createUrlClassLoader(externalLibraries)

  /**
   * Identity of every library in [externalLibraries], indexed by its system independent path.
   *
   * [binaryCache] is shared by all the class loaders of the module and outlives them, so it must be able to tell whether an entry it holds
   * still corresponds to the library this loader would load the class from. The identity includes the modification time of the jar, which
   * means a library that was replaced in place (the path alone would not change) counts as a different dependency and its entries are
   * dropped from the cache rather than served stale.
   */
  private val libraryIdentities: Map<String, String> = computeLibraryIdentities(externalLibraries)

  /** List of the FQCN of the classes loaded from the project. */
  val projectLoadedClassNames: Set<String>
    get() = _projectLoadedClassNames

  /** List of the FQCN of the classes loaded from the outside the project. */
  val nonProjectLoadedClassNames: Set<String>
    get() = _nonProjectLoadedClassNames

  /** [ModificationTracker] that changes every time the classes overlay has changed. */
  private val overlayManager: ClassLoaderOverlays = ModuleClassLoaderOverlays.getInstance(buildTargetReference)

  /** Modification count for the overlay when this [ModuleClassLoaderImpl] was created, used for out-of-date detection. */
  @GuardedBy("overlayManager") private var initialOverlayModificationStamp = overlayManager.modificationStamp

  /**
   * Whether this [ModuleClassLoaderImpl] resolves project classes through the Fast Preview overlay. Loaders created while Fast Preview is
   * disabled never consult [overlayManager], see [createOptionalOverlayLoader].
   */
  private val usesOverlayLoader: Boolean

  private fun createProjectLoader(
    loader: DelegatingClassLoader.Loader,
    dependenciesLoader: DelegatingClassLoader.Loader?,
    onClassRewrite: (String, Long, Int) -> Unit,
  ) =
    AsmTransformingLoader(
      projectTransforms,
      ListeningLoader(loader, onAfterLoad = { fqcn, _ -> _projectLoadedClassNames.add(fqcn) }),
      PseudoClassLocatorForLoader(listOfNotNull(projectSystemLoader, dependenciesLoader, parentLoader).asSequence(), parentClassLoader),
      ClassWriter.COMPUTE_FRAMES,
      onClassRewrite,
    )

  private fun createNonProjectLoader(
    nonProjectTransforms: ClassTransform,
    binaryCache: ClassBinaryCache,
    onClassLoaded: (String) -> Unit,
    onClassRewrite: (String, Long, Int) -> Unit,
  ): DelegatingClassLoader.Loader {
    // Non project classes loading pipeline
    val nonProjectTransformationId = nonProjectTransforms.id
    // map of fqcn -> library identity used to be able to insert classes into the ClassBinaryCache. Classes coming from a library that is
    // not a current dependency (see libraryIdentities) are not cached, since the cache would reject them anyway.
    val fqcnToLibraryIdentity = ConcurrentHashMap<String, String>()
    val jarLoader =
      NameRemapperLoader(
        ClassLoaderLoader(externalLibrariesClassLoader) { fqcn, path, _ ->
          URLUtil.splitJarUrl(path)?.first?.let { rawPath ->
            val libraryPath =
              FileUtil.toSystemIndependentName(
                runCatching {
                  if (rawPath.startsWith("file:", ignoreCase = true)) {
                    Path.of(URI.create(rawPath)).toString()
                  } else {
                    Path.of(URLUtil.unescapePercentSequences(rawPath)).toString()
                  }
                }
                  .getOrElse {
                    val extracted = URLUtil.extractPath(rawPath)
                    runCatching { Path.of(URLUtil.unescapePercentSequences(extracted)).toString() }.getOrDefault(extracted)
                  }
              )
            libraryIdentities[libraryPath]?.let { libraryIdentity -> fqcnToLibraryIdentity[fqcn] = libraryIdentity }
          }
        },
        ::onDiskClassNameLookup,
      )
    // Loads a fake saved state registry, when [ViewTreeLifecycleOwner] requests a mocked lifecycle.
    // See also ViewTreeLifecycleTransform to check when this fake class gets created.
    val fakeSavedStateRegistryLoader = FakeSavedStateRegistryLoader(jarLoader)

    // Tree of the class Loaders:
    // Each node of this tree checks if it can load the current class, it delegates to its subtree
    // otherwise.
    return ListeningLoader(
      delegate =
        ClassBinaryCacheLoader(
          delegate =
            ListeningLoader(
              delegate =
                AsmTransformingLoader(
                  transform = nonProjectTransforms,
                  delegate = FakeNavigationEventDispatcherOwnerLoader(delegate = fakeSavedStateRegistryLoader),
                  pseudoClassLocator =
                    PseudoClassLocatorForLoader(
                      loaders = listOfNotNull(jarLoader, parentLoader).asSequence(),
                      fallbackClassloader = parentClassLoader,
                    ),
                  asmFlags = ClassWriter.COMPUTE_MAXS,
                  onRewrite = onClassRewrite,
                ),
              onAfterLoad = { fqcn, bytes ->
                // Map the fqcn to the library it was loaded from and insert the class into the class
                // binary cache
                fqcnToLibraryIdentity[onDiskClassNameLookup(fqcn)]?.let { libraryIdentity ->
                  binaryCache.put(fqcn, nonProjectTransformationId, libraryIdentity, bytes)
                }
              },
            ),
          transformationId = nonProjectTransformationId,
          binaryCache = binaryCache,
        ),
      onBeforeLoad = {
        if (it == "kotlinx.coroutines.android.AndroidDispatcherFactory") {
          // Hide this class to avoid the coroutines in the project loading the AndroidDispatcherFactory for now.
          // b/162056408
          //
          // Throwing an exception here (other than ClassNotFoundException) will force the  FastServiceLoader to fallback to the regular
          // class loading. This allows us to inject our own DispatcherFactory, specific to Layoutlib.
          throw IllegalArgumentException("AndroidDispatcherFactory not supported by layoutlib")
        }
      },
      // Called on the outer loader so non-project loaded classes are recorded on both cache hits and cache misses
      // (the inner delegate is bypassed on ClassBinaryCache hits).
      onAfterLoad = { fqcn, _ -> onClassLoaded(fqcn) },
    )
  }

  init {
    // The binary cache is shared by all the class loaders of a module and only returns a class if the library it was cached from is still
    // one of the dependencies of the module. It has no way of knowing what those dependencies are unless it is told, so without this call
    // every lookup is rejected (and the corresponding entry dropped), which makes the cache write-only.
    binaryCache.setDependencies(libraryIdentities.values)

    val nonProjectLoader =
      createNonProjectLoader(nonProjectTransforms, binaryCache, { _nonProjectLoadedClassNames.add(it) }, onClassRewrite)
    usesOverlayLoader = FastPreviewManager.getInstance(buildTargetReference.project).isEnabled
    // Project classes loading pipeline
    val projectLoader =
      if (!usesOverlayLoader) {
        createProjectLoader(projectSystemLoader, nonProjectLoader, onClassRewrite)
      } else {
        MultiLoader(
          createOptionalOverlayLoader(nonProjectLoader, onClassRewrite),
          createProjectLoader(projectSystemLoader, nonProjectLoader, onClassRewrite),
        )
      }
    val allLoaders = listOfNotNull(projectLoader, nonProjectLoader, RecyclerViewAdapterLoader())
    loader = MultiLoaderWithAffinity(allLoaders)
  }

  /** Creates an overlay loader. See [OverlayLoader]. */
  private fun createOptionalOverlayLoader(
    dependenciesLoader: DelegatingClassLoader.Loader?,
    onClassRewrite: (String, Long, Int) -> Unit,
  ): DelegatingClassLoader.Loader {
    return createProjectLoader(OverlayLoader(overlayManager), dependenciesLoader, onClassRewrite)
  }

  override fun loadClass(fqcn: String): ByteArray? {
    if (isDisposed) {
      // TODO(b/445923198): improve lifecycle management of ClassLoaders and RenderTasks
      // It is known that this may happen due to race conditions around the lifecycle of
      // RenderTasks and ClassLoaders. So we only log this as a warning if disposal of this
      // class loader happened more than a second ago (which could indicate an actual issue).
      // Otherwise we log it as debug
      val log: (String, Throwable) -> Unit =
        if (System.currentTimeMillis() - disposalTimestampMillis!! > 1.seconds.inWholeMilliseconds) logger::warn else logger::debug
      log("Using already disposed ModuleClassLoaderImpl $this", Throwable(Disposer.getDisposalTrace(this)))
      if (!fqcn.startsWith("${INTERNAL_PACKAGE}kotlinx.coroutines")) {
        // Allow for the loading of coroutine classes even it this class loader has been disposed,
        // as that can otherwise cause a non-recoverable crash of the coroutine DefaultExecutor
        return null
      }
    }
    return loader.loadClass(fqcn).also {
      // Dispose happened concurrently to loading a class, clean up again to be safe
      if (isDisposed) {
        logger.info("Disposed while loading a class $this")
        dispose()
      }
    }
  }

  fun getResources(name: String): Enumeration<URL> = externalLibrariesClassLoader.getResources(name)

  fun getResource(name: String): URL? = externalLibrariesClassLoader.getResource(name)

  override fun dispose() {
    // Do not update disposal time if already disposed, but invalidate caches anyway
    disposalTimestampMillis = disposalTimestampMillis ?: System.currentTimeMillis()
    projectSystemLoader.invalidateCaches()
  }

  /**
   * Returns if the overlay is up-to-date, **rebasing [initialOverlayModificationStamp] onto the current stamp** when this loader cannot
   * possibly be affected by the overlay change.
   *
   * [OverlayLoader] is only ever reachable through [createProjectLoader], so everything the overlay has ever served for this loader is
   * recorded in [_projectLoadedClassNames]. An empty set therefore means this loader has defined nothing that a new overlay could shadow,
   * and since the overlay is consulted at load time rather than snapshotted at construction, every class it loads from now on already comes
   * from the new overlay. Such a loader is indistinguishable from a freshly created one, so the stamp is moved forward instead of reporting
   * it out-of-date. This is what lets pre-loaded class loaders (see [ModuleClassLoaderHatchery]) and loaders that have not rendered yet
   * survive a Fast Preview compilation instead of being rebuilt from scratch.
   *
   * The [usesOverlayLoader] guard is required: a loader created while Fast Preview was disabled has no [OverlayLoader] in its pipeline and
   * would never see the pushed classes, so it must still be discarded.
   *
   * Note that light R classes are defined by the parent `LibraryResourceClassLoader` without going through [_projectLoadedClassNames]. That
   * does not affect this check, because Fast Preview only ever compiles edited source files into the overlay, never resources.
   */
  private fun isOverlayUpToDate(): Boolean =
    synchronized(overlayManager) {
      val currentStamp = overlayManager.modificationStamp
      if (currentStamp == initialOverlayModificationStamp) return@synchronized true
      if (usesOverlayLoader && _projectLoadedClassNames.isEmpty()) {
        initialOverlayModificationStamp = currentStamp
        return@synchronized true
      }
      return@synchronized false
    }

  /** Checks whether the binary dependencies (and their modification timestamps) are up to date. */
  fun areDependenciesUpToDate(buildTargetReference: BuildTargetReference?): Boolean {
    if (buildTargetReference?.moduleIfNotDisposed == null) return true
    val currentLibraries = buildTargetReference.externalLibraries
    if (currentLibraries.size < libraryIdentities.size) return false
    val seenLibraries = HashSet<String>(currentLibraries.size)
    for (path in currentLibraries) {
      val libraryPath = FileUtil.toSystemIndependentName(path.toString())
      if (!seenLibraries.add(libraryPath)) continue
      val expectedIdentity = libraryIdentities[libraryPath] ?: return false
      val modificationTime = runCatching { Files.getLastModifiedTime(path).toMillis() }.getOrDefault(-1L)
      if (expectedIdentity != "$libraryPath@$modificationTime") return false
    }
    return seenLibraries.size == libraryIdentities.size
  }

  private val isUserCodeUpToDateCached: ChangeTrackerCachedValue<Boolean> = ChangeTrackerCachedValue.softReference()

  /** Checks whether any of the .class files loaded by this loader have changed since the creation of this class loader. */
  fun isUserCodeUpToDate(buildTargetReference: BuildTargetReference?): Boolean {
    return if (buildTargetReference == null) {
      true
    }
    // Cache the result of isUserCodeUpToDateNonCached until any PSI modifications have happened.
    else {
      val overlayModificationTracker = ModuleClassLoaderOverlays.getInstance(buildTargetReference).modificationTracker
      // Avoid the cached value holding "this"
      val thisReference = WeakReference(this)
      runBlocking {
        ChangeTrackerCachedValue.get(
          isUserCodeUpToDateCached,
          { thisReference.get()?.isUserCodeUpToDateNonCached() ?: false },
          ChangeTracker(
            ChangeTracker { PsiModificationTracker.getInstance(buildTargetReference.project).modificationCount },
            ChangeTracker { overlayModificationTracker.modificationCount },
          ),
        )
      }
    }
  }

  /**
   * Checks whether any of the .class files loaded by this loader have changed since the creation of this class loader. This method just
   * provides the non-cached version of {@link #isUserCodeUpToDate}. {@link #isUserCodeUpToDate} will cache the result of this call until a
   * PSI modification happens.
   *
   * This is intentionally not a pure function: [isOverlayUpToDate] may advance [initialOverlayModificationStamp].
   * [ChangeTrackerCachedValue] gives no guarantee about how often or on how many threads it invokes its provider. That is fine here because
   * the side effect is idempotent, happens under the [overlayManager] monitor, and can only move the stamp forward to a value it has
   * already observed. Leaving the stamp behind is always the conservative direction, so a lost update just makes the next check stricter.
   */
  private fun isUserCodeUpToDateNonCached() = projectSystemLoader.isUpToDate() && isOverlayUpToDate()
}
