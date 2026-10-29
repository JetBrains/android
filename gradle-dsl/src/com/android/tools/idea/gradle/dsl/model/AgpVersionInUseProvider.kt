// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.android.tools.idea.gradle.dsl.model

import com.android.tools.idea.gradle.dsl.parser.semantics.AndroidGradlePluginVersion
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project

interface AgpVersionInUseProvider {
  fun getAgpVersionInUse(project: Project): AndroidGradlePluginVersion?

  companion object {
    @JvmField
    val EP: ExtensionPointName<AgpVersionInUseProvider> =
      ExtensionPointName.create("com.android.tools.idea.gradle.dsl.agpVersionInUseProvider")
  }
}
