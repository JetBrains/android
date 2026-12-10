/*
 * Copyright (C) 2017 The Android Open Source Project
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
package com.android.tools.idea.gradle.actions;

import static com.android.tools.idea.testing.Facets.createAndAddAndroidFacet;
import static com.android.tools.idea.testing.Facets.createAndAddGradleFacet;
import static com.google.common.truth.Truth.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.MockitoAnnotations.initMocks;

import com.android.tools.idea.gradle.project.build.invoker.GradleBuildInvoker;
import com.intellij.ide.trustedProjects.TrustedProjects;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.actionSystem.Presentation;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Ref;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.ServiceContainerUtil;
import com.intellij.testFramework.TestActionEvent;
import com.intellij.testFramework.TrustedProjectsTestUtil;
import java.util.ArrayList;
import java.util.List;
import org.mockito.Mock;

/**
 * Tests for {@link AssembleGradleProjectWithTestsAction}.
 */
public class AssembleGradleProjectWithTestsActionTest extends HeavyPlatformTestCase {
  @Mock private GradleBuildInvoker myBuildInvoker;
  private AssembleGradleProjectWithTestsAction myAction;

  @Override
  protected void setUp() throws Exception {
    super.setUp();
    initMocks(this);

    Project project = getProject();
    ServiceContainerUtil.replaceService(project, GradleBuildInvoker.class, myBuildInvoker, getTestRootDisposable());

    myAction = new AssembleGradleProjectWithTestsAction();
  }

  public void testDoPerform() {
    // Method to test.
    myAction.doPerform(TestActionEvent.createTestEvent(), getProject());

    // Verify.
    verify(myBuildInvoker).assembleWithTests();
  }

  // JetBrains patch: IntelliJ IDEA has to offer the Assemble actions of Android Studio, because its Build Project only compiles
  // and skips the native build of CMake and ndk-build modules.
  public void testAssembleActionsAreInBuildMenu() {
    ActionManager actionManager = ActionManager.getInstance();
    assertThat(actionManager.getAction("AssembleGradleModule")).isInstanceOf(AssembleGradleModuleAction.class);
    assertThat(actionManager.getAction("MakeGradleProject")).isInstanceOf(AssembleGradleProjectAction.class);
    assertThat(actionManager.getAction("AssembleGradleProjectWithTests")).isInstanceOf(AssembleGradleProjectWithTestsAction.class);
    DefaultActionGroup buildMenu = (DefaultActionGroup)actionManager.getAction("BuildMenu");
    assertThat(menuActionIds(actionManager, buildMenu))
      .containsAllOf("AssembleGradleModule", "MakeGradleProject", "AssembleGradleProjectWithTests", "Android.BuildApkOrBundle")
      .inOrder();
  }

  public void testAssembleActionsShowInIdeaOnlyWithAndroidModel() throws Throwable {
    createAndAddGradleFacet(getModule());
    assertThat(assembleActionStates()).containsExactly("hidden", "hidden", "hidden");
    assertThat(assembleActionStatesInUntrustedProject()).containsExactly("hidden", "hidden", "hidden");

    createAndAddAndroidFacet(getModule()).getProperties().ALLOW_USER_CONFIGURATION = false;
    assertThat(assembleActionStates()).doesNotContain("hidden");
    assertThat(assembleActionStatesInUntrustedProject()).containsExactly("disabled", "disabled", "disabled");
  }

  private List<String> assembleActionStates() {
    List<String> states = new ArrayList<>();
    for (String id : List.of("AssembleGradleModule", "MakeGradleProject", "AssembleGradleProjectWithTests")) {
      AnAction action = ActionManager.getInstance().getAction(id);
      AnActionEvent event = TestActionEvent.createTestEvent(action, SimpleDataContext.getProjectContext(getProject()));
      action.update(event);
      Presentation presentation = event.getPresentation();
      states.add(!presentation.isVisible() ? "hidden" : presentation.isEnabled() ? "enabled" : "disabled");
    }
    return states;
  }

  private List<String> assembleActionStatesInUntrustedProject() throws Throwable {
    Ref<List<String>> states = new Ref<>();
    TrustedProjectsTestUtil.withTrustedProjectsCheckEnabled(() -> {
      TrustedProjects.setProjectTrusted(getProject(), false);
      try {
        states.set(assembleActionStates());
      }
      finally {
        TrustedProjects.setProjectTrusted(getProject(), true);
      }
    });
    return states.get();
  }

  private static List<String> menuActionIds(ActionManager actionManager, DefaultActionGroup group) {
    List<String> ids = new ArrayList<>();
    for (AnAction child : group.getChildren(actionManager)) {
      String id = actionManager.getId(child);
      if (id != null) {
        ids.add(id);
      }
      if (child instanceof DefaultActionGroup && !((DefaultActionGroup)child).isPopup()) {
        ids.addAll(menuActionIds(actionManager, (DefaultActionGroup)child));
      }
    }
    return ids;
  }
}
