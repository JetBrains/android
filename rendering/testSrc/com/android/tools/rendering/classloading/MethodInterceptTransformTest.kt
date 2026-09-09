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
package com.android.tools.rendering.classloading

import com.android.tools.rendering.classloading.test.sandboxing.MethodInterceptInterface
import com.android.tools.rendering.classloading.test.sandboxing.MethodInterceptTest
import java.io.StringWriter
import kotlin.reflect.jvm.javaMethod
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.jetbrains.org.objectweb.asm.ClassReader
import org.jetbrains.org.objectweb.asm.ClassWriter
import org.jetbrains.org.objectweb.asm.Handle
import org.jetbrains.org.objectweb.asm.Opcodes
import org.jetbrains.org.objectweb.asm.Type

class DoNotIntercept {
  fun noArgsInstanceMethod() {
    println("DoNotIntercept#noArgsInstanceMethod")
  }

  companion object {
    @JvmStatic
    fun noArgsStaticMethod() {
      println("DoNotIntercept#noArgsStaticMethod")
    }
  }
}

interface CallerInterface {
  fun testInstanceNoArgsCall()

  fun testStaticNoArgsCall()

  fun testInstanceArgsCall()

  fun testStaticArgsCall()

  fun testConstructorCall()

  fun testInterfaceCall()
}

class Caller() : CallerInterface {
  override fun testInstanceNoArgsCall() {
    DoNotIntercept().noArgsInstanceMethod()
    MethodInterceptTest().noArgsInstanceMethod()
  }

  override fun testStaticNoArgsCall() {
    DoNotIntercept.noArgsStaticMethod()
    MethodInterceptTest.noArgsStaticMethod()
  }

  override fun testInstanceArgsCall() {
    // The method just contains a local variable and a try catch to exercise a bit more the complex
    // frame handling and ensuring that the intercept does not break the stackmap.
    val preexistingLocal = "String.Arg".replace(".", "")
    try {
      MethodInterceptTest().instanceMethod(123, 98765L, preexistingLocal)
    } catch (e: ClassNotFoundException) {
      println(preexistingLocal)
    }
    println("Intercept")
  }

  override fun testStaticArgsCall() {
    // The method just contains a local variable and a try catch to exercise a bit more the complex
    // frame handling and ensuring that the intercept does not break the stackmap.
    val preexistingLocal = "String.Arg".replace(".", "")
    try {
      MethodInterceptTest.staticMethod(123, 98765L, preexistingLocal)
    } catch (e: ClassNotFoundException) {
      call(e)
    }
  }

  override fun testConstructorCall() {
    MethodInterceptTest(123)
  }

  override fun testInterfaceCall() {
    val iface: MethodInterceptInterface = MethodInterceptTest()
    iface.interfaceMethod()
  }

  companion object {
    fun call(t: Throwable) {
      t.printStackTrace()
    }
  }
}

class MethodInterceptTransformTest {
  /** [StringWriter] that stores the decompiled classes after they've been transformed. */
  private val afterTransformTrace = StringWriter()

  /** [StringWriter] that stores the decompiled classes before they've been transformed. */
  private val beforeTransformTrace = StringWriter()

  // This will log to the stdout logging information that might be useful debugging failures.
  // The logging only happens if the test fails.
  @get:Rule
  val onFailureRule =
    object : TestWatcher() {
      override fun failed(e: Throwable?, description: Description?) {
        super.failed(e, description)

        println("\n---- Classes before transformation ----")
        println(beforeTransformTrace)
        println("\n---- Classes after transformation ----")
        println(afterTransformTrace)
      }
    }

  @Before
  fun setUp() {
    Trampoline.callLog.clear()
  }

  @Test
  fun `check instance intercept`() {
    val testClassLoader =
      setupTestClassLoaderWithTransformation(mapOf("Test" to Caller::class.java), beforeTransformTrace, afterTransformTrace) { visitor ->
        MethodInterceptTransform(
          visitor,
          virtualTrampolineMethod = Trampoline::invoke.javaMethod!!,
          staticTrampolineMethod = Trampoline::invokeStatic.javaMethod!!,
          shouldIntercept = { className, _ -> className == Type.getInternalName(MethodInterceptTest::class.java) },
        )
      }

    val methodIntercept = testClassLoader.loadClass("Test").getDeclaredConstructor().newInstance() as CallerInterface
    methodIntercept.testInstanceNoArgsCall()

    assertEquals(
      """
      STATIC com/android/tools/rendering/classloading/test/sandboxing/MethodInterceptTest <init> null
      VIRTUAL MethodInterceptTest@1 com/android/tools/rendering/classloading/test/sandboxing/MethodInterceptTest noArgsInstanceMethod null
      """
        .trimIndent(),
      Trampoline.callLog.toString().trim(),
    )

    Trampoline.callLog.clear()

    methodIntercept.testInstanceArgsCall()
    assertEquals(
      """
      STATIC com/android/tools/rendering/classloading/test/sandboxing/MethodInterceptTest <init> null
      VIRTUAL MethodInterceptTest@1 com/android/tools/rendering/classloading/test/sandboxing/MethodInterceptTest instanceMethod 123,98765,StringArg
      """
        .trimIndent(),
      Trampoline.callLog.toString().trim(),
    )
  }

  @Test
  fun `check static intercept`() {
    val testClassLoader =
      setupTestClassLoaderWithTransformation(mapOf("Test" to Caller::class.java), beforeTransformTrace, afterTransformTrace) { visitor ->
        MethodInterceptTransform(
          visitor,
          virtualTrampolineMethod = Trampoline::invoke.javaMethod!!,
          staticTrampolineMethod = Trampoline::invokeStatic.javaMethod!!,
          shouldIntercept = { className, _ -> className.startsWith(Type.getInternalName(MethodInterceptTest::class.java)) },
        )
      }

    val methodIntercept = testClassLoader.loadClass("Test").getDeclaredConstructor().newInstance() as CallerInterface
    methodIntercept.testStaticNoArgsCall()

    assertEquals(
      "STATIC com/android/tools/rendering/classloading/test/sandboxing/MethodInterceptTest noArgsStaticMethod null",
      Trampoline.callLog.toString().trim(),
    )

    Trampoline.callLog.clear()

    methodIntercept.testStaticArgsCall()
    assertEquals(
      "STATIC com/android/tools/rendering/classloading/test/sandboxing/MethodInterceptTest staticMethod 123,98765,StringArg",
      Trampoline.callLog.toString().trim(),
    )
  }

  @Test
  fun `check constructor intercept`() {
    val testClassLoader =
      setupTestClassLoaderWithTransformation(mapOf("Test" to Caller::class.java), beforeTransformTrace, afterTransformTrace) { visitor ->
        MethodInterceptTransform(
          visitor,
          virtualTrampolineMethod = Trampoline::invoke.javaMethod!!,
          staticTrampolineMethod = Trampoline::invokeStatic.javaMethod!!,
          shouldIntercept = { className, methodName ->
            className.startsWith(Type.getInternalName(MethodInterceptTest::class.java)) && methodName == "<init>"
          },
        )
      }

    val methodIntercept = testClassLoader.loadClass("Test").getDeclaredConstructor().newInstance() as CallerInterface
    methodIntercept.testConstructorCall()

    assertEquals(
      "STATIC com/android/tools/rendering/classloading/test/sandboxing/MethodInterceptTest <init> 123",
      Trampoline.callLog.toString().trim(),
    )
  }

  @Test
  fun `check interface intercept`() {
    val testClassLoader =
      setupTestClassLoaderWithTransformation(mapOf("Test" to Caller::class.java), beforeTransformTrace, afterTransformTrace) { visitor ->
        MethodInterceptTransform(
          visitor,
          virtualTrampolineMethod = Trampoline::invoke.javaMethod!!,
          staticTrampolineMethod = Trampoline::invokeStatic.javaMethod!!,
          shouldIntercept = { className, _ -> className == Type.getInternalName(MethodInterceptInterface::class.java) },
        )
      }

    val methodIntercept = testClassLoader.loadClass("Test").getDeclaredConstructor().newInstance() as CallerInterface
    methodIntercept.testInterfaceCall()

    assertEquals(
      "VIRTUAL MethodInterceptTest@1 com/android/tools/rendering/classloading/test/sandboxing/MethodInterceptInterface interfaceMethod null",
      Trampoline.callLog.toString().trim(),
    )
  }

  @Test
  fun `check broken trampoline`() {
    try {
      setupTestClassLoaderWithTransformation(mapOf("Test" to Caller::class.java), beforeTransformTrace, afterTransformTrace) { visitor ->
        MethodInterceptTransform(
          visitor,
          virtualTrampolineMethod = BrokenTrampoline::invoke.javaMethod!!,
          staticTrampolineMethod = Trampoline::invokeStatic.javaMethod!!,
          shouldIntercept = { className, _ -> className.startsWith(Type.getInternalName(MethodInterceptTest::class.java)) },
        )
      }
    } catch (e: AssertionError) {
      assertEquals(
        "Virtual trampoline method descriptor must be (Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;[Ljava/lang/Object;)V but was (Ljava/lang/String;[Ljava/lang/Object;)V",
        e.message,
      )
    }

    try {
      setupTestClassLoaderWithTransformation(mapOf("Test" to Caller::class.java), beforeTransformTrace, afterTransformTrace) { visitor ->
        MethodInterceptTransform(
          visitor,
          virtualTrampolineMethod = Trampoline::invoke.javaMethod!!,
          staticTrampolineMethod = BrokenTrampoline::invokeStatic.javaMethod!!,
          shouldIntercept = { className, _ -> className.startsWith(Type.getInternalName(MethodInterceptTest::class.java)) },
        )
      }
    } catch (e: AssertionError) {
      assertEquals(
        "Static trampoline method descriptor must be (Ljava/lang/String;Ljava/lang/String;[Ljava/lang/Object;)V but was (Ljava/lang/String;Ljava/lang/String;)V",
        e.message,
      )
    }
  }

  @Test
  fun `check LDC MethodHandle intercept`() {
    val cw = ClassWriter(ClassWriter.COMPUTE_FRAMES or ClassWriter.COMPUTE_MAXS)
    cw.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, "TestLdc", null, "java/lang/Object", null)
    val mv = cw.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "test", "()V", null, null)
    mv.visitCode()
    val handle = Handle(Opcodes.H_INVOKEVIRTUAL, "java/lang/ProcessBuilder", "start", "()Ljava/lang/Process;", false)
    mv.visitLdcInsn(handle)
    mv.visitInsn(Opcodes.POP)
    mv.visitInsn(Opcodes.RETURN)
    mv.visitMaxs(1, 0)
    mv.visitEnd()
    cw.visitEnd()
    val originalBytes = cw.toByteArray()

    val transformedWriter = ClassWriter(ClassWriter.COMPUTE_FRAMES or ClassWriter.COMPUTE_MAXS)
    val transform =
      MethodInterceptTransform(
        transformedWriter,
        virtualTrampolineMethod = Trampoline::invoke.javaMethod!!,
        staticTrampolineMethod = Trampoline::invokeStatic.javaMethod!!,
        memberCheckTrampolineMethod = Trampoline::checkMemberAccess.javaMethod!!,
        shouldIntercept = { className, methodName -> className == "java/lang/ProcessBuilder" && methodName == "start" },
      )
    ClassReader(originalBytes).accept(transform, 0)
    val transformedBytes = transformedWriter.toByteArray()

    val loader =
      object : ClassLoader(MethodInterceptTransformTest::class.java.classLoader) {
        fun define(name: String, bytes: ByteArray): Class<*> = defineClass(name, bytes, 0, bytes.size)
      }
    val loadedClass = loader.define("TestLdc", transformedBytes)
    loadedClass.getMethod("test").invoke(null)

    assertEquals(
      "CHECK_MEMBER_ACCESS java/lang/ProcessBuilder start",
      Trampoline.callLog.toString().trim(),
    )
  }

  @Test
  fun `check method handle ldc with shouldInterceptMember`() {
    Trampoline.callLog.clear()
    val cw = ClassWriter(ClassWriter.COMPUTE_FRAMES or ClassWriter.COMPUTE_MAXS)
    cw.visit(Opcodes.V11, Opcodes.ACC_PUBLIC, "TestLdcMember", null, "java/lang/Object", null)
    val mv = cw.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "test", "()V", null, null)
    mv.visitCode()
    val handle = Handle(Opcodes.H_INVOKEVIRTUAL, "sun/misc/Unsafe", "allocateMemory", "(J)J", false)
    mv.visitLdcInsn(handle)
    mv.visitInsn(Opcodes.POP)
    mv.visitInsn(Opcodes.RETURN)
    mv.visitMaxs(1, 0)
    mv.visitEnd()
    cw.visitEnd()
    val originalBytes = cw.toByteArray()

    val transformedWriter = ClassWriter(ClassWriter.COMPUTE_FRAMES or ClassWriter.COMPUTE_MAXS)
    val transform =
      MethodInterceptTransform(
        transformedWriter,
        virtualTrampolineMethod = Trampoline::invoke.javaMethod!!,
        staticTrampolineMethod = Trampoline::invokeStatic.javaMethod!!,
        memberCheckTrampolineMethod = Trampoline::checkMemberAccess.javaMethod!!,
        shouldInterceptMember = { className, _ -> className.startsWith("sun/misc/") },
      )
    ClassReader(originalBytes).accept(transform, 0)
    val transformedBytes = transformedWriter.toByteArray()

    val loader =
      object : ClassLoader(MethodInterceptTransformTest::class.java.classLoader) {
        fun define(name: String, bytes: ByteArray): Class<*> = defineClass(name, bytes, 0, bytes.size)
      }
    val loadedClass = loader.define("TestLdcMember", transformedBytes)
    loadedClass.getMethod("test").invoke(null)

    assertEquals(
      "CHECK_MEMBER_ACCESS sun/misc/Unsafe allocateMemory",
      Trampoline.callLog.toString().trim(),
    )
  }

  object Trampoline {
    val callLog = StringBuilder()

    @JvmStatic
    fun invoke(instance: Any, ownerClass: String, method: String, params: Array<Any>?): Unit {
      callLog.appendLine("VIRTUAL $instance $ownerClass $method ${params?.joinToString(",")}")
    }

    @JvmStatic
    fun invokeStatic(ownerClass: String, method: String, params: Array<Any>?): Unit {
      callLog.appendLine("STATIC $ownerClass $method ${params?.joinToString(",")}")
    }

    @JvmStatic
    fun checkMemberAccess(ownerClass: String, method: String): Unit {
      callLog.appendLine("CHECK_MEMBER_ACCESS $ownerClass $method")
    }
  }

  /** A trampoline with the wrong signatures. */
  object BrokenTrampoline {
    val callLog = StringBuilder()

    @JvmStatic fun invoke(method: String, params: Array<Any>?): Unit = error("Broken trampoline")

    @JvmStatic fun invokeStatic(ownerClass: String, method: String): Unit = error("Broken trampoline")
  }
}
