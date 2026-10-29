// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.android.tools.idea.gradle.dsl.model

import com.android.tools.idea.gradle.dsl.api.ProjectBuildModel
import com.android.tools.idea.gradle.dsl.parser.semantics.AndroidGradlePluginVersion
import com.google.common.truth.Truth.assertThat
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.project.Project
import com.intellij.testFramework.DisposableRule
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.ProjectRule
import org.junit.Rule
import org.junit.Test

class AgpVersionInUseProviderTest {
  @get:Rule val projectRule = ProjectRule()
  @get:Rule val disposableRule = DisposableRule()

  @Test
  fun testProjectBuildModelContextGetsAgpVersionFromFirstProviderThatKnowsIt() {
    val agpVersion = AndroidGradlePluginVersion.parse("9.1.0-alpha03")
    useProviders(provider(null), provider(agpVersion), provider(AndroidGradlePluginVersion.parse("8.0.0")))

    assertThat(agpVersionInProjectBuildModelContext()).isEqualTo(agpVersion)
  }

  @Test
  fun testProjectBuildModelContextHasNoAgpVersionWhenNoProviderKnowsIt() {
    useProviders(provider(null))

    assertThat(agpVersionInProjectBuildModelContext()).isNull()
  }

  private fun useProviders(vararg providers: AgpVersionInUseProvider) {
    ExtensionTestUtil.maskExtensions(AgpVersionInUseProvider.EP, providers.toList(), disposableRule.disposable)
  }

  private fun agpVersionInProjectBuildModelContext(): AndroidGradlePluginVersion? {
    val project = projectRule.project
    return runReadAction { ProjectBuildModel.get(project).context.agpVersion }
  }

  private fun provider(agpVersion: AndroidGradlePluginVersion?) = object : AgpVersionInUseProvider {
    override fun getAgpVersionInUse(project: Project) = agpVersion
  }
}
