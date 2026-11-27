/*
 * Copyright (C) 2019 The Android Open Source Project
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
package com.android.tools.idea.gradle.filters;

import static com.google.wireless.android.sdk.stats.GradleSyncStats.Trigger.TRIGGER_USER_REQUEST_RERUN_WITH_ADDITIONAL_OPTIONS;

import com.android.tools.idea.gradle.project.sync.GradleSyncInvoker;
import com.intellij.execution.filters.Filter;
import com.intellij.execution.filters.HyperlinkInfo;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTask;
import com.intellij.openapi.externalSystem.service.internal.ExternalSystemResolveProjectTask;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;
import java.util.List;
import com.intellij.util.ArrayUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.plugins.gradle.execution.GradleExecutionConsoleContributor;
import org.jetbrains.plugins.gradle.execution.filters.GradleReRunBuildFilter;

@ApiStatus.Internal
public final class AndroidGradleExecutionConsoleContributor implements GradleExecutionConsoleContributor {
  public static final Key<String[]> EXTRA_GRADLE_COMMAND_LINE_OPTIONS_KEY = Key.create("extra.gradle.command.line.options");

  @Override
  public Filter @NotNull [] getConsoleFilters(@NotNull Project project,
                                              @NotNull ExternalSystemTask task,
                                              @Nullable ExecutionEnvironment env) {
    // Register AndroidReRunSyncFilter for Gradle Sync tasks.
    // The default filter calls refreshProject from ExternalSystemUtil, which corresponds to GradleSyncInvoker in Android Studio.
    if (task instanceof ExternalSystemResolveProjectTask resolveProjectTask) {
      return new Filter[]{new AndroidReRunSyncFilter(resolveProjectTask.getExternalProjectPath())};
    }
    return Filter.EMPTY_ARRAY;
  }

  @Override
  public AnAction @NotNull [] getContextActions(@NotNull Project project,
                                                @NotNull ExternalSystemTask task,
                                                @Nullable ExecutionEnvironment env) {
    // adds additional actions group to popup menu item to the sync tree view
    if (task instanceof ExternalSystemResolveProjectTask) {
      return new AnAction[]{ActionManager.getInstance().getAction("Android.BuildTree.AdditionalActions")};
    }
    return AnAction.EMPTY_ARRAY;
  }

  public static class AndroidReRunSyncFilter extends GradleReRunBuildFilter {
    public AndroidReRunSyncFilter(@NotNull String projectPath) {
      super(projectPath);
    }

    @NotNull
    @Override
    protected HyperlinkInfo getHyperLinkInfo(@NotNull List<String> options) {
      // Create a hyperlink that when clicked invoking Gradle Sync with the given command line options.
      return (project) -> {
        project.putUserData(EXTRA_GRADLE_COMMAND_LINE_OPTIONS_KEY, ArrayUtil.toStringArray(options));
        GradleSyncInvoker.getInstance()
          .requestProjectSync(project, new GradleSyncInvoker.Request(TRIGGER_USER_REQUEST_RERUN_WITH_ADDITIONAL_OPTIONS), null);
      };
    }
  }
}
