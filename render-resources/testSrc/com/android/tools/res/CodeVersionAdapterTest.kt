// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.android.tools.res

import org.junit.Assert.assertNull
import org.junit.Test

class CodeVersionAdapterTest {
  @Test
  fun testNoPluginDescriptor() {
    assertNull(CodeVersionAdapter.getCodeVersion())
  }
}
