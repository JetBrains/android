// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.android.tools.idea.gradle.util

import com.android.tools.idea.gradle.dsl.model.AgpVersionInUseProvider
import com.android.tools.idea.gradle.dsl.parser.semantics.AndroidGradlePluginVersion
import com.intellij.openapi.project.Project

internal class GradleAgpVersionInUseProvider : AgpVersionInUseProvider {
  override fun getAgpVersionInUse(project: Project): AndroidGradlePluginVersion? =
    GradleProjectSystemUtil.getAndroidGradleModelVersionInUse(project)?.let { AndroidGradlePluginVersion.parse(it.toString()) }
}
