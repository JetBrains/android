// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
// JetBrains patch (RIDER-140168): This test checks that the cache version comes from the owning plugin, which Rider needs.
// Keep this test and update it with the hook.
package com.android.tools.res

import com.intellij.ide.plugins.cl.PluginAwareClassLoader
import com.intellij.openapi.extensions.PluginDescriptor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

class CodeVersionAdapterTest {
  @Test
  fun testNoPluginDescriptor() {
    assertNull(CodeVersionAdapter.getCodeVersion())
  }

  @Test
  fun testPluginAwareClassLoaderSuppliesVersion() {
    val descriptor = mock(PluginDescriptor::class.java)
    `when`(descriptor.version).thenReturn("2026.2.1")
    val delegate = mock(PluginAwareClassLoader::class.java)
    `when`(delegate.pluginDescriptor).thenReturn(descriptor)
    val className = CodeVersionAdapter::class.java.name
    val classBytes = CodeVersionAdapter::class.java.classLoader
      .getResourceAsStream("${className.replace('.', '/')}.class")!!
      .use { it.readBytes() }
    val loader = object : ClassLoader(CodeVersionAdapter::class.java.classLoader), PluginAwareClassLoader by delegate {
      override fun loadClass(name: String, resolve: Boolean): Class<*> {
        if (name == className) {
          val loaded = findLoadedClass(name) ?: defineClass(name, classBytes, 0, classBytes.size)
          if (resolve) resolveClass(loaded)
          return loaded
        }
        return super.loadClass(name, resolve)
      }
    }
    val adapterClass = loader.loadClass(className)
    assertSame(loader, adapterClass.classLoader)
    assertEquals("2026.2.1", adapterClass.getMethod("getCodeVersion").invoke(null))
  }
}
