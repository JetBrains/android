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
package com.android.tools.rendering.security

import com.android.tools.rendering.classloading.ClassTransform
import com.android.tools.rendering.classloading.ClassVisitorUniqueIdProvider
import com.android.tools.rendering.classloading.MethodInterceptTransform
import java.net.Socket
import java.net.URL
import kotlin.reflect.jvm.javaMethod
import org.jetbrains.annotations.VisibleForTesting
import org.jetbrains.org.objectweb.asm.ClassVisitor
import org.jetbrains.org.objectweb.asm.Opcodes

/** [ClassVisitor] that uses [MethodInterceptTransform] to intercept the relevant calls. */
private class RenderSandboxTransform(delegate: ClassVisitor) :
  ClassVisitor(
    Opcodes.ASM9,
    MethodInterceptTransform(
      delegate,
      RenderSandboxTransformTrampoline::invoke.javaMethod!!,
      RenderSandboxTransformTrampoline::invokeStatic.javaMethod!!,
      RenderSandboxTransformTrampoline::checkMemberAccess.javaMethod!!,
      RenderSandboxTransformTrampoline::checkFieldAccessTrampoline.javaMethod!!,
      shouldInstrument = { _, _ -> true },
      shouldInterceptWithOpcode = RenderSandboxTransformTrampoline::shouldIntercept,
      shouldInterceptField = RenderSandboxTransformTrampoline::shouldInterceptField,
      shouldInterceptMember = RenderSandboxTransformTrampoline::shouldInterceptPolymorphic,
    ),
  ),
  ClassVisitorUniqueIdProvider {
  override val uniqueId: String = RenderSandboxTransform::class.qualifiedName!!
}

/**
 * An interface to be implemented to sandbox certain IO/System operations in the rendering pipeline. This is meant to be used in place of
 * the [RenderSecurityManager]. This [RenderSandbox] is not meant as a security measure but more as a barrier to avoid mistakes and stop
 * operations that could cause the Preview to misbehave.
 *
 * The [RenderSandbox] is used to intercept the following operations:
 * - File operations
 * - URI/URL operations
 * - Socket operations
 * - Path operations
 * - System operations
 * - Class loading
 * - Execution of commands
 *
 * The `check*` operations might throw a [SecurityException] if the operation is not allowed.
 */
interface RenderSandbox {
  /** Checks write operations to the given [absolutePath]. */
  fun checkFileRead(absolutePath: String)

  /** Checks write operations to the given [absolutePath]. */
  fun checkFileWrite(absolutePath: String)

  /** Guards class loading operations like [Class.forName] or [ClassLoader.loadClass] */
  fun checkClassLoad(classFqn: String)

  /** Guards the access to [System.exit]. */
  fun checkSystemExit()

  /** Guards the access to [System.getProperties], [System.setProperty] and [System.getProperty]. */
  fun checkPropertyAccess()

  /** Guards the access to [System.getenv]. */
  fun checkEnvAccess()

  /** Guards the access to [System.setIn], [System.setOut] and [System.setErr]. */
  fun checkSystemIoSet()

  /** Guards [Class.getResource] and [Class.getResourceAsStream]. */
  fun checkResourceLoad(resourceName: String)

  /**
   * Guards against API making remote connections like:
   * - [URL.openConnection] and [URL.getContent].
   * - [Socket.connect] and [Socket.bind]
   */
  fun checkConnection()

  /** Guards [Runtime.exec] and [ProcessBuilder.start]. */
  fun checkProcessExec()

  /** Guards [Runtime.load] and [Runtime.loadLibrary]. */
  fun checkLoadLibrary(library: String)

  /** Guards creation of custom class loaders. */
  fun checkCreateClassLoader()

  /** Guards access to the system clipboard. */
  fun checkClipboard()

  /** Guards access to the system event queue. */
  fun checkEventQueue()

  /** Guards access to print jobs. */
  fun checkPrintJob()

  /** Guards access to ImageIO SPI registries and plugin scanning. */
  fun checkImageIo()

  /** Guards access to read individual system properties. */
  fun checkPropertyRead(propertyName: String)

  /** Guards access to write individual system properties. */
  fun checkPropertyWrite(propertyName: String)

  /** Guards reflective access to restricted methods. */
  fun checkReflectionInvoke(owner: String, name: String)

  /** Guards reflective access to restricted methods. */
  fun checkReflectionInvoke(clazz: Class<*>, name: String) {
    checkReflectionInvoke(clazz.name.replace('.', '/'), name)
  }

  /** Guards reflective access to restricted fields. */
  fun checkFieldAccess(owner: String, name: String)

  /** Guards reflective access to restricted fields. */
  fun checkFieldAccess(clazz: Class<*>, name: String) {
    checkFieldAccess(clazz.name.replace('.', '/'), name)
  }

  /** Guards access to sun.misc.Unsafe. */
  fun checkUnsafeAccess()

  /** Guards dynamic class definition via MethodHandles.Lookup. */
  fun checkDefineClass()

  /** Guards ObjectInputStream deserialization. */
  fun checkObjectInputStream(ois: java.io.ObjectInputStream)

  /** Guards against concurrent/async execution (e.g. CompletableFuture, ForkJoinPool, Executors). */
  fun checkConcurrency()

  /** Guards setting JVM-wide URLStreamHandlerFactory or similar factories. */
  fun checkSetFactory()

  /** Guards ScriptEngineManager instantiation and classloader access. */
  fun checkScriptEngine()

  /** Guards ServiceLoader service loading. */
  fun checkServiceLoader()

  /** Guards access to java.beans.XMLDecoder deserialization. */
  fun checkXmlDecoder()

  /** Guards registration of Cleaner actions. */
  fun checkCleaner()

  /** Guards registration and raising of OS/JVM signals. */
  fun checkSignal()

  /** Guards against modification of internal rendering service and executor state. */
  fun checkRenderExecutor()

  /** Guards access to a class's class loader via [Class.getClassLoader]. */
  fun checkGetClassLoader(clazz: Class<*>)

  /**
   * Guards against navigating class loaders (e.g. [ClassLoader.getParent], [Thread.getContextClassLoader],
   * [ClassLoader.getSystemClassLoader]).
   */
  fun checkClassLoaderAccess()

  companion object {
    /**
     * Currently active [RenderSandbox]. Uses [InheritableThreadLocal] so that each render thread has its own sandbox state, and any child
     * threads spawned by custom views inherit the sandbox state, preventing ThreadGroup escapes.
     */
    private val threadLocalSandbox =
      object : InheritableThreadLocal<RenderSandbox>() {
        override fun initialValue(): RenderSandbox = AllowAllRenderSandbox
      }

    /** Set the current active [RenderSandbox] and returns the previous one for this thread. */
    @VisibleForTesting
    @JvmStatic
    fun setRenderSandbox(renderSandbox: RenderSandbox): RenderSandbox {
      val previous = threadLocalSandbox.get()
      threadLocalSandbox.set(renderSandbox)
      return previous
    }

    /** Get the current active [RenderSandbox] for this thread. */
    @JvmStatic fun getRenderSandbox(): RenderSandbox = threadLocalSandbox.get()

    /** Runs the given [block] with the given sandbox. */
    @JvmStatic
    fun <T> computeWithSandbox(sandbox: RenderSandbox, block: () -> T): T {
      val previousSandbox = setRenderSandbox(sandbox)
      try {
        return block()
      } finally {
        setRenderSandbox(previousSandbox)
      }
    }

    /** Runs the given [block] with the given sandbox. */
    @JvmStatic fun runWithSandbox(sandbox: RenderSandbox, block: () -> Unit) = computeWithSandbox(sandbox, block)

    /** Runs the given [block] without a sandbox enabled. */
    @JvmStatic fun <T> computeWithoutSandbox(block: () -> T): T = computeWithSandbox(AllowAllRenderSandbox, block)

    /** Runs the given [block] without a sandbox enabled. */
    @JvmStatic
    fun runWithoutSandbox(block: () -> Unit) {
      runWithSandbox(AllowAllRenderSandbox, block)
    }

    /** Returns the [ClassVisitor] that applies the transformations required to call into the [RenderSandbox]. */
    @JvmStatic fun getClassTransform(delegate: ClassVisitor): ClassVisitor = RenderSandboxTransform(delegate)

    /**
     * Returns the [ClassTransform] that applies the transformations required to call into the [RenderSandbox]. This version is optimized
     * with a `shouldRewrite` predicate that performs a fast constant-pool scan to skip classes that don't need instrumentation.
     */
    @JvmStatic
    fun getClassTransform(): ClassTransform =
      ClassTransform(
        listOf(java.util.function.Function<ClassVisitor, ClassVisitor> { visitor -> RenderSandboxTransform(visitor) }),
        RenderSandboxTransformTrampoline::couldIntercept,
      )
  }
}

open class RenderSandboxDelegate(private val delegate: RenderSandbox) : RenderSandbox {
  override fun checkFileRead(absolutePath: String) = delegate.checkFileRead(absolutePath)

  override fun checkFileWrite(absolutePath: String) = delegate.checkFileWrite(absolutePath)

  override fun checkClassLoad(classFqn: String) = delegate.checkClassLoad(classFqn)

  override fun checkSystemExit() = delegate.checkSystemExit()

  override fun checkPropertyAccess() = delegate.checkPropertyAccess()

  override fun checkEnvAccess() = delegate.checkEnvAccess()

  override fun checkSystemIoSet() = delegate.checkSystemIoSet()

  override fun checkResourceLoad(resourceName: String) = delegate.checkResourceLoad(resourceName)

  override fun checkConnection() = delegate.checkConnection()

  override fun checkProcessExec() = delegate.checkProcessExec()

  override fun checkLoadLibrary(library: String) = delegate.checkLoadLibrary(library)

  override fun checkCreateClassLoader() = delegate.checkCreateClassLoader()

  override fun checkClipboard() = delegate.checkClipboard()

  override fun checkEventQueue() = delegate.checkEventQueue()

  override fun checkPrintJob() = delegate.checkPrintJob()

  override fun checkImageIo() = delegate.checkImageIo()

  override fun checkPropertyRead(propertyName: String) = delegate.checkPropertyRead(propertyName)

  override fun checkPropertyWrite(propertyName: String) = delegate.checkPropertyWrite(propertyName)

  override fun checkReflectionInvoke(owner: String, name: String) = delegate.checkReflectionInvoke(owner, name)

  override fun checkReflectionInvoke(clazz: Class<*>, name: String) = delegate.checkReflectionInvoke(clazz, name)

  override fun checkFieldAccess(owner: String, name: String) = delegate.checkFieldAccess(owner, name)

  override fun checkFieldAccess(clazz: Class<*>, name: String) = delegate.checkFieldAccess(clazz, name)

  override fun checkUnsafeAccess() = delegate.checkUnsafeAccess()

  override fun checkDefineClass() = delegate.checkDefineClass()

  override fun checkObjectInputStream(ois: java.io.ObjectInputStream) = delegate.checkObjectInputStream(ois)

  override fun checkConcurrency() = delegate.checkConcurrency()

  override fun checkSetFactory() = delegate.checkSetFactory()

  override fun checkScriptEngine() = delegate.checkScriptEngine()

  override fun checkServiceLoader() = delegate.checkServiceLoader()

  override fun checkXmlDecoder() = delegate.checkXmlDecoder()

  override fun checkCleaner() = delegate.checkCleaner()

  override fun checkSignal() = delegate.checkSignal()

  override fun checkRenderExecutor() = delegate.checkRenderExecutor()

  override fun checkGetClassLoader(clazz: Class<*>) = delegate.checkGetClassLoader(clazz)

  override fun checkClassLoaderAccess() = delegate.checkClassLoaderAccess()
}

/** A [RenderSandbox] implementation that denies everything by default. */
object DenyAllRenderSandbox : RenderSandbox {
  override fun checkFileWrite(absolutePath: String) {
    throw SecurityException("checkFileWrite $absolutePath")
  }

  override fun checkFileRead(absolutePath: String) {
    throw SecurityException("checkFileRead $absolutePath")
  }

  override fun checkClassLoad(classFqn: String) {
    throw SecurityException("checkClassLoad $classFqn")
  }

  override fun checkSystemExit() {
    throw SecurityException("checkSystemExit")
  }

  override fun checkPropertyAccess() {
    throw SecurityException("checkPropertyAccess")
  }

  override fun checkEnvAccess() {
    throw SecurityException("checkEnvAccess")
  }

  override fun checkSystemIoSet() {
    throw SecurityException("checkSystemIoSet")
  }

  override fun checkResourceLoad(resourceName: String) {
    throw SecurityException("checkResourceLoad $resourceName")
  }

  override fun checkConnection() {
    throw SecurityException("checkConnection")
  }

  override fun checkProcessExec() {
    throw SecurityException("checkProcessExec")
  }

  override fun checkLoadLibrary(library: String) {
    throw SecurityException("checkLoadLibrary $library")
  }

  override fun checkCreateClassLoader() {
    throw SecurityException("checkCreateClassLoader")
  }

  override fun checkClipboard() {
    throw SecurityException("checkClipboard")
  }

  override fun checkEventQueue() {
    throw SecurityException("checkEventQueue")
  }

  override fun checkPrintJob() {
    throw SecurityException("checkPrintJob")
  }

  override fun checkImageIo() {
    throw SecurityException("checkImageIo")
  }

  override fun checkPropertyRead(propertyName: String) {
    throw SecurityException("checkPropertyRead $propertyName")
  }

  override fun checkPropertyWrite(propertyName: String) {
    throw SecurityException("checkPropertyWrite $propertyName")
  }

  override fun checkReflectionInvoke(owner: String, name: String) {
    if (RenderSandboxTransformTrampoline.shouldInterceptPolymorphic(owner, name)) {
      throw SecurityException("Reflection access to restricted method: $owner#$name")
    }
  }

  override fun checkReflectionInvoke(clazz: Class<*>, name: String) {
    if (RenderSandboxTransformTrampoline.shouldInterceptPolymorphic(clazz, name)) {
      throw SecurityException("Reflection access to restricted method: ${clazz.name.replace('.', '/')}#$name")
    }
  }

  override fun checkFieldAccess(owner: String, name: String) {
    if (RenderSandboxTransformTrampoline.shouldInterceptField(owner, name)) {
      throw SecurityException("Reflection access to restricted field: $owner#$name")
    }
  }

  override fun checkFieldAccess(clazz: Class<*>, name: String) {
    if (RenderSandboxTransformTrampoline.shouldInterceptField(clazz, name)) {
      throw SecurityException("Reflection access to restricted field: ${clazz.name.replace('.', '/')}#$name")
    }
  }

  override fun checkUnsafeAccess() {
    throw SecurityException("Access to sun.misc.Unsafe is denied")
  }

  override fun checkDefineClass() {
    throw SecurityException("checkDefineClass")
  }

  override fun checkObjectInputStream(ois: java.io.ObjectInputStream) {
    throw SecurityException("Access to ObjectInputStream is denied")
  }

  override fun checkConcurrency() {
    throw SecurityException("checkConcurrency")
  }

  override fun checkSetFactory() {
    throw SecurityException("checkSetFactory")
  }

  override fun checkScriptEngine() {
    throw SecurityException("checkScriptEngine")
  }

  override fun checkServiceLoader() {
    throw SecurityException("checkServiceLoader")
  }

  override fun checkXmlDecoder() {
    throw SecurityException("checkXmlDecoder")
  }

  override fun checkCleaner() {
    throw SecurityException("checkCleaner")
  }

  override fun checkSignal() {
    throw SecurityException("checkSignal")
  }

  override fun checkRenderExecutor() {
    throw SecurityException("checkRenderExecutor")
  }

  override fun checkGetClassLoader(clazz: Class<*>) {
    throw SecurityException("checkGetClassLoader")
  }

  override fun checkClassLoaderAccess() {
    throw SecurityException("checkClassLoaderAccess")
  }
}

/** A default [RenderSandbox] does not do anything. */
object AllowAllRenderSandbox : RenderSandbox {
  override fun checkFileRead(absolutePath: String) {}

  override fun checkFileWrite(absolutePath: String) {}

  override fun checkClassLoad(classFqn: String) {}

  override fun checkSystemExit() {}

  override fun checkPropertyAccess() {}

  override fun checkEnvAccess() {}

  override fun checkSystemIoSet() {}

  override fun checkResourceLoad(resourceName: String) {}

  override fun checkConnection() {}

  override fun checkProcessExec() {}

  override fun checkLoadLibrary(library: String) {}

  override fun checkCreateClassLoader() {}

  override fun checkClipboard() {}

  override fun checkEventQueue() {}

  override fun checkPrintJob() {}

  override fun checkImageIo() {}

  override fun checkPropertyRead(propertyName: String) {}

  override fun checkPropertyWrite(propertyName: String) {}

  override fun checkReflectionInvoke(owner: String, name: String) {}

  override fun checkReflectionInvoke(clazz: Class<*>, name: String) {}

  override fun checkFieldAccess(owner: String, name: String) {}

  override fun checkFieldAccess(clazz: Class<*>, name: String) {}

  override fun checkUnsafeAccess() {}

  override fun checkDefineClass() {}

  override fun checkObjectInputStream(ois: java.io.ObjectInputStream) {}

  override fun checkConcurrency() {}

  override fun checkSetFactory() {}

  override fun checkScriptEngine() {}

  override fun checkServiceLoader() {}

  override fun checkXmlDecoder() {}

  override fun checkCleaner() {}

  override fun checkSignal() {}

  override fun checkRenderExecutor() {}

  override fun checkGetClassLoader(clazz: Class<*>) {}

  override fun checkClassLoaderAccess() {}
}
