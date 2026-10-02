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
package com.android.tools.idea.testing;

import static com.android.SdkConstants.DOT_GRADLE;
import static com.android.SdkConstants.DOT_VERSIONS_DOT_TOML;
import static com.android.SdkConstants.EXT_GRADLE_DECLARATIVE;
import static com.android.SdkConstants.EXT_GRADLE_KTS;
import static com.android.SdkConstants.FN_BUILD_GRADLE;
import static com.android.SdkConstants.FN_BUILD_GRADLE_DECLARATIVE;
import static com.android.SdkConstants.FN_BUILD_GRADLE_KTS;
import static com.android.SdkConstants.FN_GRADLE_PROPERTIES;
import static com.android.SdkConstants.FN_SETTINGS_GRADLE;
import static com.android.SdkConstants.FN_SETTINGS_GRADLE_DECLARATIVE;
import static com.android.SdkConstants.FN_SETTINGS_GRADLE_KTS;
import static com.android.tools.idea.Projects.getBaseDirPath;
import static com.android.tools.idea.projectsystem.ProjectSystemUtil.getProjectSystem;
import static com.android.tools.idea.sdk.IdeSdks.MAC_JDK_CONTENT_PATH;
import static com.android.tools.idea.testing.AgpVersionSoftwareEnvironmentDescriptor.AGP_CURRENT;
import static com.android.tools.idea.testing.AgpVersionSoftwareEnvironmentUtil.resolveAgpVersionSoftwareEnvironment;
import static com.android.tools.idea.testing.FileSubject.file;
import static com.google.common.truth.Truth.assertAbout;
import static com.google.common.truth.Truth.assertThat;
import static com.intellij.ide.impl.NewProjectUtil.applyJdkToProject;
import static com.intellij.openapi.application.ActionsKt.invokeAndWaitIfNeeded;
import static com.intellij.openapi.command.WriteCommandAction.runWriteCommandAction;
import static com.intellij.openapi.projectRoots.JavaSdkVersion.JDK_11;
import static com.intellij.openapi.util.io.FileUtil.copyDir;
import static com.intellij.openapi.util.io.FileUtil.notNullize;
import static com.intellij.openapi.util.text.StringUtil.isEmpty;
import static com.intellij.openapi.vfs.VfsUtil.findFileByIoFile;
import static java.util.Collections.emptyList;
import static java.util.concurrent.TimeUnit.MINUTES;
import static org.jetbrains.plugins.gradle.properties.GradlePropertiesFileKt.GRADLE_JAVA_HOME_PROPERTY;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.android.builder.model.SyncIssue;
import com.android.ide.common.repository.AgpVersion;
import com.android.sdklib.AndroidVersion;
import com.android.testutils.TestUtils;
import com.android.tools.idea.IdeInfo;
import com.android.tools.idea.concurrency.CoroutinesTestUtilsKt;
import com.android.tools.idea.flags.StudioFlags;
import com.android.tools.idea.gradle.model.IdeSyncIssue;
import com.android.tools.idea.gradle.plugin.AgpVersions;
import com.android.tools.idea.gradle.project.build.invoker.GradleBuildInvoker;
import com.android.tools.idea.gradle.project.build.invoker.GradleBuildResult;
import com.android.tools.idea.gradle.project.build.invoker.GradleInvocationResult;
import com.android.tools.idea.gradle.project.sync.GradleSyncInvoker;
import com.android.tools.idea.gradle.project.sync.issues.SyncIssues;
import com.android.tools.idea.gradle.project.sync.setup.post.ProjectStructureUsageTrackerManager;
import com.android.tools.idea.gradle.util.GradleProjectSystemUtil;
import com.android.tools.idea.gradle.util.GradleProperties;
import com.android.tools.idea.gradle.util.GradleWrapper;
import com.android.tools.idea.gradle.util.LocalProperties;
import com.android.tools.idea.project.AndroidRunConfigurationsManager;
import com.android.tools.idea.sdk.AndroidSdkPathStore;
import com.android.tools.idea.sdk.IdeSdks;
import com.google.common.base.Joiner;
import com.google.common.base.Splitter;
import com.google.common.base.Strings;
import com.google.common.collect.Iterables;
import com.google.common.collect.Lists;
import com.google.common.util.concurrent.ListenableFuture;
import com.intellij.gradle.toolingExtension.util.GradleVersionUtil;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.externalSystem.service.project.manage.SourceFolderManager;
import com.intellij.openapi.externalSystem.service.project.manage.SourceFolderManagerImpl;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.projectRoots.JavaSdk;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.projectRoots.impl.SdkConfigurationUtil;
import com.intellij.openapi.roots.ProjectRootManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.util.ThrowableConsumer;
import com.intellij.util.ThrowableRunnable;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import junit.framework.TestCase;
import kotlin.Unit;
import org.gradle.util.GradleVersion;
import org.jetbrains.android.AndroidTestBase;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public class AndroidGradleTests {
  private static final Logger LOG = Logger.getInstance(AndroidGradleTests.class);
  private static final Pattern REPOSITORIES_PATTERN = Pattern.compile("repositories[ ]+\\{");
  private static final Pattern GOOGLE_REPOSITORY_PATTERN = Pattern.compile("google\\(\\)");
  private static final Pattern JCENTER_REPOSITORY_PATTERN = Pattern.compile("jcenter\\(\\)");
  private static final Pattern MAVEN_CENTRAL_REPOSITORY_PATTERN = Pattern.compile("mavenCentral\\(\\)");
  private static final Pattern GRADLE_PLUGIN_PORTAL_REPOSITORY_PATTERN = Pattern.compile("gradlePluginPortal\\(\\)");
  private static final Pattern MAVEN_REPOSITORY_PATTERN = Pattern.compile("maven \\{.*http.*\\}");
  /**
   * Property name that allows adding multiple local repositories via JVM properties
   */
  private static final String ADDITIONAL_REPOSITORY_PROPERTY = "idea.test.gradle.additional.repositories";
  private static final long DEFAULT_TIMEOUT_SOURCES_FOLDER_UPDATES_MILLIS = 1000;
  private static final String NDK_VERSION_PLACEHOLDER = "// ndkVersion \"{placeholder}\"";
  /**
   * Matches the ways test projects apply the Kotlin Multiplatform plugin: the plugin ID (also used in version catalogs), the legacy
   * plugin ID and the Kotlin DSL accessor.
   */
  private static final Pattern KOTLIN_MULTIPLATFORM_PLUGIN_PATTERN =
    Pattern.compile("org\\.jetbrains\\.kotlin\\.multiplatform|['\"]kotlin-multiplatform['\"]|kotlin\\(\\s*\"multiplatform\"\\s*\\)");
  @Nullable private static Boolean useRemoteRepositories = null;

  public static void waitForSourceFolderManagerToProcessUpdates(@NotNull Project project) throws Exception {
    waitForSourceFolderManagerToProcessUpdates(project, null);
  }

  public static void waitForSourceFolderManagerToProcessUpdates(@NotNull Project project, @Nullable Long timeoutMillis) throws Exception {
    long timeout = (timeoutMillis == null) ? DEFAULT_TIMEOUT_SOURCES_FOLDER_UPDATES_MILLIS : timeoutMillis;
    // TODO(2025-01-01) Revise and simplify code below after youtrack issue fixed
    // PlatformTestUtil.waitForFuture() pumps the EDT queue using UIUtil.dispatchAllInvocationEvents(),
    // which may flush VFS events on the EDT, thus the operationsStates list might get mutated. This all happens in a "callback" during
    // iteration over operationsStates, so it can trigger a CME (even though everything is happening on the same thread).
    // b/331382821
    // https://youtrack.jetbrains.com/issue/IDEA-350259
    List<Future<?>> pendingRunConfigurations = new ArrayList<>();
    ((SourceFolderManagerImpl)SourceFolderManager.getInstance(project)).consumeBulkOperationsState(future -> {
      pendingRunConfigurations.add(future);
      return null;
    });
    for (Future<?> future : pendingRunConfigurations) {
      PlatformTestUtil.waitForFuture(future, timeout);
    }
  }

  public static void waitForCreateRunConfigurations(@NotNull Project project) throws Exception {
    AndroidRunConfigurationsManager.getInstance(project).consumeBulkOperationsState((job) -> {
      CoroutinesTestUtilsKt.waitCoroutinesBlocking(job);
      return Unit.INSTANCE;
    });
  }

  public static void waitForProjectStructureUsageTracker(@NotNull Project project) throws Exception {
    ProjectStructureUsageTrackerManager.getInstance(project).consumeBulkOperationsState((job) -> {
      CoroutinesTestUtilsKt.waitCoroutinesBlocking(job);
      return Unit.INSTANCE;
    });
  }

  protected static GradleInvocationResult invokeGradleTasks(@NotNull Project project, @Nullable Long timeoutMillis, @NotNull String... tasks) {
    assertThat(tasks).named("Gradle tasks").isNotEmpty();
    File projectDir = getBaseDirPath(project);
    // Tests should not need to access the network
    return invokeGradle(project, gradleInvoker ->
      gradleInvoker.executeTasks(
        GradleBuildInvoker.Request.builder(project, projectDir, tasks)
          .setCommandLineArguments(
            shouldUseRemoteRepositories()
              ? emptyList()
              : Lists.newArrayList("--offline")
          )
          .build()
      ), timeoutMillis);
  }

  @NotNull
  protected static <T extends GradleBuildResult> T invokeGradle(
    @NotNull Project project,
    @NotNull Function<GradleBuildInvoker, ListenableFuture<T>> invocation) {
    return invokeGradle(project, invocation, null);
  }

  private static <T extends GradleBuildResult> T invokeGradle(
    @NotNull Project project,
    @NotNull Function<GradleBuildInvoker, ListenableFuture<T>> invocation,
    @Nullable Long sourceFolderTimeoutMillis
  ) {
    GradleBuildInvoker gradleBuildInvoker = GradleBuildInvoker.getInstance(project);

    ListenableFuture<T> future = invocation.apply(gradleBuildInvoker);

    T result;
    try {
      result = future.get(5, MINUTES);
    }
    catch (Exception e) {
      throw new RuntimeException(e);
    }

    AndroidTestBase.refreshProjectFiles();
    ApplicationManager.getApplication().invokeAndWait(() -> {
      try {
        waitForSourceFolderManagerToProcessUpdates(project, sourceFolderTimeoutMillis);
      }
      catch (Exception e) {
        e.printStackTrace();
      }
    });
    assert result != null;
    return result;
  }

  /**
   * Thrown when Android Studios Gradle imports obtains and SyncIssues from Gradle that have SyncIssues.SEVERITY_ERROR.
   */
  public static class SyncIssuesPresentError extends AssertionError {
    @NotNull
    private final List<IdeSyncIssue> issues;

    public SyncIssuesPresentError(@NotNull String message, @NotNull List<IdeSyncIssue> issues) {
      super(message);
      this.issues = issues;
    }

    @NotNull
    public List<IdeSyncIssue> getIssues() {
      return issues;
    }
  }

  public static void updateToolingVersionsAndPaths(@NotNull File path,
                                                   @NotNull ResolvedAgpVersionSoftwareEnvironment agpVersion,
                                                   @Nullable String ndkVersion,
                                                   @NotNull List<File> localRepos,
                                                   @Nullable Boolean builtInKotlinEnabled) throws IOException {
    internalUpdateToolingVersionsAndPaths(path, true, agpVersion, ndkVersion, localRepos, true, builtInKotlinEnabled, null);
  }

  private static void internalUpdateToolingVersionsAndPaths(@NotNull File path,
                                                            boolean isRoot,
                                                            @NotNull ResolvedAgpVersionSoftwareEnvironment agpEnvironment,
                                                            @Nullable String ndkVersion,
                                                            @NotNull List<File> localRepos,
                                                            boolean syncEnabled,
                                                            @Nullable Boolean builtInKotlinEnabled,
                                                            @Nullable Boolean keepKotlinGradlePluginEnabled) throws IOException {

    // Tools/base versions are the same but with then major incremented by 23
    int firstSeparator = agpEnvironment.getAgpVersion().indexOf('.');
    int majorVersion = Integer.parseInt(agpEnvironment.getAgpVersion().substring(0, firstSeparator)) + 23;
    String toolsBaseVersion = majorVersion + agpEnvironment.getAgpVersion().substring(firstSeparator);
    boolean builtInKotlin = (builtInKotlinEnabled != null) ? builtInKotlinEnabled : getBuiltInKotlinEnabled(path, agpEnvironment);
    // Kotlin Multiplatform projects keep their explicit Kotlin Gradle plugin (see migrateBuildFileToBuiltInKotlin). This is decided
    // once for the whole project, including included builds such as build-logic, because Gradle loads a single KGP per classloader.
    boolean keepKotlinGradlePlugin = (keepKotlinGradlePluginEnabled != null)
                                     ? keepKotlinGradlePluginEnabled
                                     : builtInKotlin && usesKotlinMultiplatform(path);
    BasicFileAttributes fileAttributes;
    try {
      fileAttributes = Files.readAttributes(path.toPath(), BasicFileAttributes.class);
    }
    catch (NoSuchFileException e) {
      return;
    }

    if (fileAttributes.isDirectory()) {
      if (isRoot || new File(path, FN_SETTINGS_GRADLE).exists() || new File(path, FN_SETTINGS_GRADLE_KTS).exists()) {
        // Don't update the project if it is a buildSrc project. There could also be a project named buildSrc however
        // since this is used in tests we assume that this will never happen.
        if (path.getName().equals("buildSrc")) {
          return;
        }

        // Override settings just for tests (e.g. sdk.dir)
        updateLocalProperties(path, TestUtils.getSdk().toFile());
        updateGradleProperties(path, AgpVersion.parse(agpEnvironment.getAgpVersion()),
                               AndroidVersion.fromString(agpEnvironment.getCompileSdk()),
                               GradleVersion.version(agpEnvironment.getGradleVersion()));
        // We need the wrapper for import to succeed
        createGradleWrapper(path, agpEnvironment.getGradleVersion(), syncEnabled);
      }
      for (File child : notNullize(path.listFiles())) {
        internalUpdateToolingVersionsAndPaths(
          child, false, agpEnvironment, ndkVersion, localRepos, syncEnabled, builtInKotlin, keepKotlinGradlePlugin
        );
      }
    }
    else if (fileAttributes.isRegularFile()) {
      if (path.getPath().endsWith(DOT_GRADLE)) {
        String contentsOrig = Files.readString(path.toPath());
        String contents = contentsOrig;
        String localRepositories = getLocalRepositoriesForGroovy(localRepos);

        contents = replaceRegexGroup(contents, "classpath ['\"]com.android.tools.build:gradle:(.+)['\"]", agpEnvironment.getAgpVersion());
        contents = replaceRegexGroup(contents, "classpath ['\"]com.android.tools.build:gradle-kotlin:(.+)['\"]", agpEnvironment.getAgpVersion());
        contents = replaceRegexGroup(contents, "classpath ['\"]com.android.legacy-kapt:com.android.legacy-kapt.gradle.plugin:(.+)['\"]", agpEnvironment.getAgpVersion());
        contents = replaceRegexGroup(contents, "id ['\"]com\\.android\\..+['\"].*version ['\"](.+)['\"]", agpEnvironment.getAgpVersion());

        contents = replaceRegexGroup(contents, "ext.kotlin_version ?= ?['\"](.+)['\"]", agpEnvironment.getKotlinVersion());
        contents = replaceRegexGroup(contents, "id ['\"]org.jetbrains.kotlin..+['\"].*version ['\"](.+)['\"]",
                                     agpEnvironment.getKotlinVersion());

        contents = replaceRegexGroup(contents, "om.android.tools.lint:lint-api:(.+)['\"]", toolsBaseVersion);
        contents = replaceRegexGroup(contents, "om.android.tools.lint:lint-checks:(.+)['\"]", toolsBaseVersion);

        contents = updateBuildToolsVersion(contents);
        contents = updateCompileSdkVersion(contents, agpEnvironment.getCompileSdk());
        contents = updateTargetSdkVersion(contents, agpEnvironment.getTargetSdk());
        contents = updateMinSdkVersionOnlyIfGreaterThanExisting(contents, "minSdkVersion *[(=]? *(\\d+)");
        contents = updateMinSdkVersionOnlyIfGreaterThanExisting(contents, "minSdk *= *(\\d+)");
        contents = updateLocalRepositories(contents, localRepositories);
        contents = migrateBuildFileToBuiltInKotlin(contents, agpEnvironment.getAgpVersion(), builtInKotlin, keepKotlinGradlePlugin);

        if (ndkVersion != null) {
          contents = contents.replace(NDK_VERSION_PLACEHOLDER, String.format("ndkVersion=\"%s\"", ndkVersion));
        }

        if (!contents.equals(contentsOrig)) {
          Files.writeString(path.toPath(), contents);
        }
      }
      else if (path.getPath().endsWith(EXT_GRADLE_KTS)) {
        String contentsOrig = Files.readString(path.toPath());
        String contents = contentsOrig;
        String localRepositories = getLocalRepositoriesForKotlin(localRepos);

        contents = replaceRegexGroup(contents, "classpath\\(['\"]com.android.tools.build:gradle:(.+)['\"]", agpEnvironment.getAgpVersion());
        contents = replaceRegexGroup(contents, "id ['\"]com\\.android\\..+['\"].*version ['\"](.+)['\"]", agpEnvironment.getAgpVersion());

        contents = replaceRegexGroup(contents, "[a-zA-Z]+\\s*\\(?\\s*['\"]org.jetbrains.kotlin:kotlin[a-zA-Z\\-]*:(.+)['\"]",
                                     agpEnvironment.getKotlinVersion());
        contents = replaceRegexGroup(contents, "om.android.tools.lint:lint-api:(.+)['\"]", toolsBaseVersion);
        contents = replaceRegexGroup(contents, "om.android.tools.lint:lint-checks:(.+)['\"]", toolsBaseVersion);
        // "implementation"(kotlin("stdlib", "1.3.61"))
        contents = replaceRegexGroup(contents, "\"[a-zA-Z]+\"\\s*\\(\\s*kotlin\\(\"[a-zA-Z\\-]+\",\\s*\"(.+)\"",
                                     agpEnvironment.getKotlinVersion());
        contents = replaceRegexGroup(contents, "id ['\"]org.jetbrains.kotlin..+['\"].*version ['\"](.+)['\"]",
                                     agpEnvironment.getKotlinVersion());

        contents = replaceRegexGroup(contents, "\\(\"com.android.application\"\\) version \"(.+)\"", agpEnvironment.getAgpVersion());
        contents = replaceRegexGroup(contents, "\\(\"com.android.library\"\\) version \"(.+)\"", agpEnvironment.getAgpVersion());
        contents = replaceRegexGroup(contents, "buildToolsVersion\\(\"(.+)\"\\)", BuildEnvironment.getInstance().getBuildToolsVersion());
        contents = updateCompileSdkVersion(contents, agpEnvironment.getCompileSdk());
        contents = updateTargetSdkVersion(contents, agpEnvironment.getTargetSdk());
        contents = updateMinSdkVersionOnlyIfGreaterThanExisting(contents, "minSdkVersion[ (](\\d+)");
        contents = updateMinSdkVersionOnlyIfGreaterThanExisting(contents, "minSdk *= *(\\d+)");
        contents = updateLocalRepositories(contents, localRepositories);

        if (ndkVersion != null) {
          contents = contents.replace(NDK_VERSION_PLACEHOLDER, String.format("ndkVersion=\"%s\"", ndkVersion));
        }

        if (!contents.equals(contentsOrig)) {
          Files.writeString(path.toPath(), contents);
        }
      }
      else if (path.getPath().endsWith(EXT_GRADLE_DECLARATIVE)) {
        String contentsOrig = Files.readString(path.toPath());
        String contents = contentsOrig;
        String localRepositories = getLocalRepositoriesForDeclarative(localRepos);
        contents = replaceRegexGroup(contents, "id\\(\"com.android.ecosystem\"\\).version\\(\"(.+)\"\\)", agpEnvironment.getAgpVersion());

        final var buildEnvironment = BuildEnvironment.getInstance();
        contents = replaceRegexGroup(contents, "buildToolsVersion\\(\"(.+)\"\\)", buildEnvironment.getBuildToolsVersion());
        contents = updateCompileSdkVersion(contents, agpEnvironment.getCompileSdk());
        contents = updateTargetSdkVersion(contents, agpEnvironment.getTargetSdk());
        contents = replaceRegexGroup(contents, "\"[a-zA-Z]+\"\\s*\\(\"org.jetbrains.kotlin:kotlin-stdlib:(.+)\"\\)", agpEnvironment.getKotlinVersion());

        contents = updateLocalRepositories(contents, localRepositories);
        if (!contents.equals(contentsOrig)) {
          Files.writeString(path.toPath(), contents);
        }
      }
      else if (path.getPath().endsWith(DOT_VERSIONS_DOT_TOML)) {
        String contentsOrig = Files.readString(path.toPath());
        String contents = contentsOrig;

        contents = updateVersionInCatalog(contents, "com.android.application", agpEnvironment.getAgpVersion());
        contents = updateVersionInCatalog(contents, "org.jetbrains.kotlin.android", agpEnvironment.getKotlinVersion());
        contents = updateVersionInCatalog(contents, "com.android.library", agpEnvironment.getAgpVersion());

        if (!contents.equals(contentsOrig)) {
          Files.writeString(path.toPath(), contents);
        }
      }
    }
  }

  public static String updateVersionInCatalog(@NotNull String contents, @NotNull String pluginId, @NotNull String version) {
    // need to find out alias for version if it's there
    Pattern pattern = Pattern.compile("id\\s*=\\s*\"" + pluginId + "\",\\s*version.ref\\s*=\\s*\"(.*)\"");
    Matcher matcher = pattern.matcher(contents);
    if (matcher.find()) {
      String key = matcher.group(1);
      return replaceRegexGroup(contents, key + " *= *\"(.*)\"", version);
    } else {
      // handle map notation with version literal
      String result = replaceRegexGroup(contents, "id\\s*=\\s*\"" + pluginId + "\",\\s*version\\s*=\\s*\"(.*)\"", version);
      if(result.equals(contents)){
        // handle literal notation
        result = replaceRegexGroup(contents, "=\\s*\"" + pluginId + ":(.*)\"", version);
      }
      return result;
    }
  }

  @NotNull
  public static String updateBuildToolsVersion(@NotNull String contents) {
    return replaceRegexGroup(contents, "buildToolsVersion ['\"](.+)['\"]", BuildEnvironment.getInstance().getBuildToolsVersion());
  }

  // Matches compileSdk { ... } blocks, including single-level nested blocks like release(36) { minorApiLevel = 1 }
  private static final Pattern COMPILE_SDK_BLOCK_PATTERN =
      Pattern.compile("\\bcompileSdk\\s*\\{[^{}]*(?:\\{[^{}]*\\}[^{}]*)?\\}");

  // Matches compileSdkVersion or compileSdk declarations, including optional @Suppress("DEPRECATION")
  private static final Pattern COMPILE_SDK_LEGACY_PATTERN =
      Pattern.compile(
          "(?:@Suppress\\([\"']DEPRECATION[\"']\\)\\s*[\r\n]+\\s*)?\\bcompileSdk(?:Version)?\\b(?:\\s*\\([^)]*\\)|\\s*=\\s*['\"]?[0-9a-zA-Z._-]+['\"]?|\\s+['\"]?[0-9a-zA-Z._-]+['\"]?)");

  @Nullable
  private static String buildCompileSdkDsl(@NotNull AndroidVersion version) {
    if (version.getCodename() != null) {
      return String.format("compileSdk {\n        version = preview(\"%s\")\n    }", version.getCodename());
    }
    if (version.getApiMinorLevel() > 0) {
      return String.format(
          "compileSdk {\n        version = release(%d) {\n            minorApiLevel = %d\n        }\n    }",
          version.getApiLevel(), version.getApiMinorLevel());
    }
    if (version.getApiLevel() >= 36) {
      return String.format("compileSdk {\n        version = release(%d)\n    }", version.getApiLevel());
    }
    return null;
  }

  @NotNull
  public static String updateCompileSdkVersion(@NotNull String contents, @NotNull String compileSdkVersion) {
    try {
      AndroidVersion version = AndroidVersion.fromString(compileSdkVersion);
      String dsl = buildCompileSdkDsl(version);
      if (dsl != null) {
        Matcher blockMatcher = COMPILE_SDK_BLOCK_PATTERN.matcher(contents);
        if (blockMatcher.find()) {
          return blockMatcher.replaceAll(Matcher.quoteReplacement(dsl));
        }
        Matcher legacyMatcher = COMPILE_SDK_LEGACY_PATTERN.matcher(contents);
        if (legacyMatcher.find()) {
          return legacyMatcher.replaceAll(Matcher.quoteReplacement(dsl));
        }
      } else {
        // When downgrading to < 36, convert any existing block DSL to legacy syntax
        Matcher blockMatcher = COMPILE_SDK_BLOCK_PATTERN.matcher(contents);
        if (blockMatcher.find()) {
          contents = blockMatcher.replaceAll("compileSdk = " + compileSdkVersion);
        }
      }
    } catch (IllegalArgumentException ignored) {
    }
    contents = replaceRegexGroup(contents, "\\bcompileSdkVersion\\b *[(=]? *([0-9]+(?:\\.[0-9]+)?)", compileSdkVersion);
    contents = replaceRegexGroup(contents, "\\bcompileSdk\\b *[(=]? *([0-9]+(?:\\.[0-9]+)?)", compileSdkVersion);
    return contents;
  }

  @NotNull
  public static String updateTargetSdkVersion(@NotNull String contents, @NotNull String targetSdkVersion) {
    contents = replaceRegexGroup(contents, "\\btargetSdkVersion\\b *[(=]? *([0-9]+(?:\\.[0-9]+)?)", targetSdkVersion);
    contents = replaceRegexGroup(contents, "\\btargetSdk\\b *[(=]? *([0-9]+(?:\\.[0-9]+)?)", targetSdkVersion);
    return contents;
  }

  @NotNull
  public static String updateMinSdkVersionOnlyIfGreaterThanExisting(@NotNull String contents, String regex) {
    Pattern pattern = Pattern.compile(regex);
    Matcher matcher = pattern.matcher(contents);
    String minSdkVersion = BuildEnvironment.getInstance().getMinSdkVersion();
    if (matcher.find()) {
      try {
        if (Integer.parseInt(matcher.group(1)) < Integer.parseInt(minSdkVersion)) {
          contents = contents.substring(0, matcher.start(1)) + minSdkVersion + contents.substring(matcher.end(1));
        }
      }
      catch (NumberFormatException ignore) {
      }
    }
    return contents;
  }

  public static void updateLocalProperties(@NotNull File projectRoot, @NotNull File sdkPath) throws IOException {
    LocalProperties localProperties = new LocalProperties(projectRoot);
    assertAbout(file()).that(sdkPath).named("Android SDK path").isDirectory();
    localProperties.setAndroidSdkPath(sdkPath);
    localProperties.save();
  }

  public static void updateGradleProperties(@NotNull File projectRoot, @NotNull AgpVersion agpVersion, @NotNull AndroidVersion androidVersion, @NotNull GradleVersion gradleVersion) throws IOException {
    GradleProperties gradleProperties = new GradleProperties(new File(projectRoot, FN_GRADLE_PROPERTIES));
    // Inspired by: https://github.com/gradle/gradle/commit/8da8e742c3562a8130d3ddb5c6391d90ec565c39
    String debugIntegrationTest = System.getenv("DEBUG_INNER_TEST");
    String debugJvmArgs = "";
    if (!Strings.isNullOrEmpty(debugIntegrationTest)
        && !debugIntegrationTest.equalsIgnoreCase("n")
        && !(debugIntegrationTest.equalsIgnoreCase("attach-when-debugging") && System.getProperty("intellij.debug.agent") == null)
    ) {
      String serverArg = (debugIntegrationTest.equalsIgnoreCase("socket-listen")
                          || debugIntegrationTest.equalsIgnoreCase("attach-when-debugging")
                         ) ? "n" : "y";
      debugJvmArgs =
        String.format(
          "-agentlib:jdwp=transport=dt_socket,server=%s,suspend=n,address=5006 ",
          serverArg);
      System.out.println("***DEBUGGING GRADLE** via:" + debugJvmArgs);
    }

    gradleProperties.setJvmArgs(Strings.nullToEmpty(gradleProperties.getJvmArgs()) + " -XX:MaxMetaspaceSize=768m " + debugJvmArgs);
    // Disable Gradle file watching as it may be causing DirectoryNotEmptyException, see b/184293946.
    gradleProperties.getProperties().setProperty("org.gradle.vfs.watch", "false");
    if (StudioFlags.GRADLE_SYNC_PARALLEL_SYNC_ENABLED.get()) {
      if (GradleVersionUtil.isGradleAtLeast(gradleVersion, "9.4")) {
        gradleProperties.getProperties().setProperty("org.gradle.tooling.parallel", "true");

      } else {
        gradleProperties.getProperties().setProperty("org.gradle.parallel", "true");
      }
    }
    if (agpVersion.compareTo(AgpVersions.getLatestKnown()) < 0) {
      Set<String> current = new LinkedHashSet<>(Splitter.on(",").omitEmptyStrings().splitToList(gradleProperties.getProperties().getProperty("android.suppressUnsupportedCompileSdk", "")));
      current.add(androidVersion.getApiStringWithoutExtension());
      gradleProperties.getProperties().setProperty("android.suppressUnsupportedCompileSdk", Joiner.on(",").join(current));
    }

    // IDEA does not use AndroidStudioGradleInstallationManager, Gradle JVM in this case is not deterministic, and often falls back
    // to JAVA_HOME, which produces different results in different environments.
    gradleProperties.getProperties().setProperty(GRADLE_JAVA_HOME_PROPERTY, TestUtils.getJava17Jdk().toString());

    gradleProperties.save();
  }

  @NotNull
  public static String updateLocalRepositories(@NotNull String contents, @NotNull String localRepositories) {
    String newContents = contents;
    newContents = GOOGLE_REPOSITORY_PATTERN.matcher(newContents).replaceAll("");
    newContents = JCENTER_REPOSITORY_PATTERN.matcher(newContents).replaceAll("");
    newContents = MAVEN_CENTRAL_REPOSITORY_PATTERN.matcher(newContents).replaceAll("");
    newContents = GRADLE_PLUGIN_PORTAL_REPOSITORY_PATTERN.matcher(newContents).replaceAll("");
    newContents = MAVEN_REPOSITORY_PATTERN.matcher(newContents).replaceAll("");

    // Last, as it has maven repos
    newContents = REPOSITORIES_PATTERN.matcher(newContents).replaceAll("repositories {\n" + localRepositories);
    return newContents;
  }

  @NotNull
  public static String getLocalRepositoriesForGroovy(@NotNull List<File> localRepos) {
    // Add metadataSources to work around http://b/144088459. Wrap it in try-catch because
    // we are also using older Gradle versions that do not have this method.
    String localRepositoriesStr = StringUtil.join(
      Iterables.concat(getLocalRepositoryDirectories(), Lists.newArrayList(localRepos)),
      file -> "maven {\n" +
              "  url = \"" + file.toURI() + "\"\n" +
              "  try {\n" +
              "    metadataSources() {\n" +
              "      mavenPom()\n" +
              "      artifact()\n" +
              "    }\n" +
              "  } catch (Throwable ignored) { /* In case this Gradle version does not support this. */}\n" +
              "}", "\n");

    return appendRemoteRepositoriesIfNeeded(localRepositoriesStr);
  }

  @NotNull
  public static String getLocalRepositoriesForKotlin(@NotNull List<File> localRepos) {
    // Add metadataSources to work around http://b/144088459.
    String localRepositoriesStr = StringUtil.join(
      Iterables.concat(getLocalRepositoryDirectories(), Lists.newArrayList(localRepos)),
      file -> "maven {\n" +
              "  setUrl(\"" + file.toURI() + "\")\n" +
              "  metadataSources() {\n" +
              "    mavenPom()\n" +
              "    artifact()\n" +
              "  }\n" +
              "}", "\n");

    return appendRemoteRepositoriesIfNeeded(localRepositoriesStr);
  }

  private static String appendRemoteRepositoriesIfNeeded(@NotNull String localRepositories) {
    if (shouldUseRemoteRepositories()) {
      assert !IdeInfo.getInstance().isAndroidStudio() : "In Android Studio all the tests are hermetic. Remote repositories never needed.";
      return localRepositories + "\n" +
             "maven { setUrl(\"https://cache-redirector.jetbrains.com/jcenter/\") } // jcenter(_)\n" +
             "maven { setUrl(\"https://cache-redirector.jetbrains.com/dl.google.com.android.maven2/\") } // google(_)\n";
    }
    else {
      return localRepositories;
    }
  }

  public static boolean shouldUseRemoteRepositories() {
    if (useRemoteRepositories != null){
      return useRemoteRepositories;
    }
    return !IdeInfo.getInstance().isAndroidStudio();
  }

  public static <T extends Throwable> void disableRemoteRepositoriesDuring(ThrowableRunnable<T> r) throws T {
    useRemoteRepositories = false;
    try {
      r.run();
    } finally {
      useRemoteRepositories = null;
    }
  }

  @NotNull
  public static String getLocalRepositoriesForDeclarative(@NotNull List<File> localRepos) {
    return StringUtil.join(
      Iterables.concat(getLocalRepositoryDirectories(), localRepos),
      file -> "maven {\n" +
              "  url = uri(\"" + file.toURI() + "\")\n" +
              "}", "\n");
  }

  @NotNull
  public static Collection<File> getLocalRepositoryDirectories() {
    List<File> repositories = new ArrayList<>();

    if (IdeInfo.getInstance().isAndroidStudio()) {
      repositories.add(TestUtils.getPrebuiltOfflineMavenRepo().toFile());

      if (!TestUtils.runningFromBazel()) {
        Path repo = TestUtils.resolveWorkspacePath("out/repo");
        if (Files.exists(repo)) {
          repositories.add(repo.toFile());
        }
      }
    } else {
      assert shouldUseRemoteRepositories(): "IDEA should use real remote repositories";
    }

    // Read optional repositories passed as JVM property (see ADDITIONAL_REPOSITORY_PROPERTY)
    // This property allows multiple local repositories separated by the path separator
    String additionalRepositories = System.getProperty(ADDITIONAL_REPOSITORY_PROPERTY);
    if (additionalRepositories != null) {
      for (String repositoryPath : additionalRepositories.split(File.pathSeparator)) {
        File additionalRepositoryPathFile = new File(repositoryPath.trim());
        if (additionalRepositoryPathFile.exists() && additionalRepositoryPathFile.isDirectory()) {
          LOG.info(String.format("Added additional gradle repository '%s' from %s property",
                                 additionalRepositoryPathFile, ADDITIONAL_REPOSITORY_PROPERTY));
          repositories.add(additionalRepositoryPathFile);
        }
        else {
          LOG.info(String.format("Unable to find additional gradle repository '%s'\n" +
                                 "Check your %s property and verify the path",
                                 additionalRepositoryPathFile, ADDITIONAL_REPOSITORY_PROPERTY));
        }
      }
    }

    return repositories;
  }

  @NotNull
  private static String migrateBuildFileToBuiltInKotlin(@NotNull String contents,
                                                        @NotNull String agpVersion,
                                                        boolean builtInKotlin,
                                                        boolean keepKotlinGradlePlugin) {
    if (!builtInKotlin) return contents;

    // Top level gradle build file
    if (contents.contains("org.jetbrains.kotlin:kotlin-gradle-plugin")) {
      if (keepKotlinGradlePlugin) {
        // Kotlin Multiplatform projects keep the explicit KGP so that they run on the Kotlin version of the test environment
        // (KOTLIN_VERSION_FOR_TESTS for AGP_LATEST) instead of the older KGP that AGP depends on. Android modules in the same
        // build use it too. gradle-kotlin is still added next to it as it provides plugins such as com.android.legacy-kapt.
        if (!contents.contains("com.android.tools.build:gradle-kotlin")) {
          contents = contents.replaceFirst("([ \\t]*)(classpath\\s+['\"]org.jetbrains.kotlin:kotlin-gradle-plugin:.+['\"])",
                                           "$1$2\n$1classpath 'com.android.tools.build:gradle-kotlin:" + agpVersion + "'");
        }
      }
      else if (contents.contains("com.android.tools.build:gradle-kotlin")) {
        contents = contents.replaceAll("classpath\\s+['\"]org.jetbrains.kotlin:kotlin-gradle-plugin:.+['\"]\\s*", "");
      } else {
        contents = contents.replaceAll("classpath\\s+['\"]org.jetbrains.kotlin:kotlin-gradle-plugin:.+['\"]",
                                       "classpath 'com.android.tools.build:gradle-kotlin:" + agpVersion + "'\n");
      }
    }

    if (contents.contains("com.android.") || contents.contains("android {") || contents.contains("kotlin-android")) {
      // Remove old Kotlin plugin application
      contents = contents.replaceAll("id\\s+['\"]org.jetbrains.kotlin.android['\"].*\\s+", "");
      contents = contents.replaceAll("(?:apply\\s+plugin:|id)\\s+['\"](?:kotlin-android|kotlin-android-extensions)['\"].*\\s+", "");

      // Remove incompatible kotlinOptions block
      contents = contents.replaceAll("\\s*kotlinOptions\\s*\\{[\\s\\S]*?}", "");

      // Replace kotlin-kapt with the legacy-kapt plugin for built-in Kotlin
      contents = contents.replaceAll("((?:apply\\s+plugin:|id)\\s+)['\"]kotlin-kapt['\"]", "$1'com.android.legacy-kapt'\n");

      // Remove explicit stdlib dependencies, as they are provided by the built-in Kotlin plugin
      contents = contents.replaceAll("implementation\\s*['\"]org.jetbrains.kotlin:kotlin-stdlib-jdk.:.+['\"]\\s+", "");
    }
    return contents;
  }

  private static boolean getBuiltInKotlinEnabled(@NotNull File path, @NotNull ResolvedAgpVersionSoftwareEnvironment agpEnvironment) {
    if (!AgpVersion.parse(agpEnvironment.getAgpVersion()).isAtLeastIncludingPreviews(9, 0, 0)) {
      return false;
    }

    try {
      String value = new GradleProperties(new File(path, FN_GRADLE_PROPERTIES)).getProperties().getProperty("android.builtInKotlin");
      return !"false".equals(value);
    }
    catch (IOException e) {
      // If gradle.properties doesn't exist, assume the default.
      return true;
    }
  }

  /**
   * Returns whether any Gradle build file or version catalog under {@code root}, including included builds such as build-logic,
   * refers to the Kotlin Multiplatform plugin.
   */
  private static boolean usesKotlinMultiplatform(@NotNull File root) throws IOException {
    if (!root.exists()) return false;

    List<Path> candidates;
    try (Stream<Path> paths = Files.walk(root.toPath())) {
      candidates = paths
        .filter(it -> {
          String name = it.getFileName().toString();
          return name.endsWith(DOT_GRADLE) || name.endsWith(EXT_GRADLE_KTS) || name.endsWith(DOT_VERSIONS_DOT_TOML);
        })
        .filter(Files::isRegularFile)
        .collect(Collectors.toList());
    }
    for (Path candidate : candidates) {
      if (KOTLIN_MULTIPLATFORM_PLUGIN_PATTERN.matcher(Files.readString(candidate)).find()) {
        return true;
      }
    }
    return false;
  }

  /**
   * Takes a regex pattern with a single group in it and replace the contents of that group with a
   * new value.
   * <p>
   * For example, the pattern "Version: (.+)" with value "Test" would take the input string
   * "Version: Production" and change it to "Version: Test"
   * <p>
   * The reason such a special-case pattern substitution utility method exists is this class is
   * responsible for loading read-only gradle test files and copying them over into a mutable
   * version for tests to load. When doing so, it updates obsolete values (like old android
   * platforms) to more current versions. This lets tests continue to run whenever we update our
   * tools to the latest versions, without having to go back and change a bunch of broken tests
   * each time.
   * <p>
   * If a regex is passed in with more than one group, later groups will be ignored; and if no
   * groups are present, this will throw an exception. It is up to the caller to ensure that the
   * regex is well-formed and only includes a single group.
   *
   * @return The {@code contents} string, modified by the replacement {@code value}, (unless no
   * {@code regex} match was found).
   */
  @NotNull
  public static String replaceRegexGroup(String contents, String regex, String value) {
    Pattern pattern = Pattern.compile(regex);
    Matcher matcher = pattern.matcher(contents);
    StringBuilder sb = new StringBuilder(contents.length());
    int start = 0;
    while (matcher.find(start)) {
      sb.append(contents, start, matcher.start(1));
      sb.append(value);
      start = matcher.end(1);
    }
    sb.append(contents, start, contents.length());
    return sb.toString();
  }

  /**
   * Creates a gradle wrapper for use in tests under the {@code projectRoot}.
   */
  public static void createGradleWrapper(@NotNull File projectRoot, @NotNull String gradleVersion, boolean syncEnabled) throws IOException {
    GradleWrapper wrapper = GradleWrapper.create(projectRoot, GradleVersion.version(gradleVersion), null);
    File path = GradleProjectSystemUtil.findEmbeddedGradleDistributionFile(gradleVersion);
    if(IdeInfo.getInstance().isAndroidStudio() && syncEnabled) {
      assertThat(path).named("Gradle zip file with version: %s", gradleVersion).isNotNull();
      assertAbout(file()).that(path).named("Gradle distribution path").isFile();
      wrapper.updateDistribution(path);
    } else {
      // if test not about sync - we don't require to have gradle of certain version available
      if (path != null) {
        assertAbout(file()).that(path).named("Gradle distribution path").isFile();
        wrapper.updateDistribution(path);
      }
    }
  }

  public static void setUpSdks(@NotNull CodeInsightTestFixture fixture, @NotNull File androidSdkPath) {
    setUpSdks(fixture.getProject(), fixture.getProjectDisposable(), androidSdkPath);
  }

  public static void setUpSdks(
    @NotNull Project project,
    @NotNull Disposable projectDisposable,
    @NotNull File androidSdkPath
  ) {
    // We seem to have two different locations where the SDK needs to be specified.
    // One is whatever is already defined in the JDK Table, and the other is the global one as defined by IdeSdks.
    // Gradle import will fail if the global one isn't set.

    IdeSdks ideSdks = IdeSdks.getInstance();
    runWriteCommandAction(project, () -> {
      if (IdeInfo.getInstance().isAndroidStudio()) {
        if (!ideSdks.isUsingEnvVariableJdk()) {
          ideSdks.setUseEmbeddedJdk();
          applyJdkToProject(project, ideSdks.getJdk());
        }
        LOG.info("Set JDK to " + ideSdks.getJdkPath());
      }

      Sdks.allowAccessToSdk(projectDisposable, project);
      final var oldAndroidSdkPath = ideSdks.getAndroidSdkPath();
      ideSdks.setAndroidSdkPath(androidSdkPath);
      Disposer.register(projectDisposable, () -> {
        WriteAction.runAndWait(() -> {
            AndroidSdkPathStore.getInstance().setAndroidSdkPath(oldAndroidSdkPath != null ? oldAndroidSdkPath.toPath() : null);
        });
      });
      IdeSdks.removeJdksOn(projectDisposable);

      LOG.info("Set IDE Sdk Path to " + androidSdkPath);
    });

    Sdk currentJdk = ideSdks.getJdk();
    TestCase.assertNotNull(currentJdk);
    TestCase.assertTrue("JDK 11 is required. Found: " + currentJdk.getHomePath(),
                        IdeSdks.getInstance().isJdkCompatible(currentJdk, JDK_11));

    // IntelliJ uses project jdk for gradle import by default, see GradleProjectSettings.myGradleJvm
    if (!IdeInfo.getInstance().isAndroidStudio()) {
      WriteAction.runAndWait(() -> ProjectRootManager.getInstance(project).setProjectSdk(currentJdk));
    }
  }

  public static void prepareProjectForImportCore(@NotNull File srcRoot,
                                                 @NotNull File projectRoot,
                                                 @NotNull ThrowableConsumer<File, IOException> patcher)
    throws IOException {
    TestCase.assertTrue(srcRoot.getPath(), srcRoot.exists());

    copyDir(srcRoot, projectRoot);

    // patcher may use VFS (in fact, PropertiesFiles is using VFS now), need to refresh
    // otherwise pre-populated properties files are cleared (e.g. `android.useAndroidX` property)
    VfsUtil.markDirtyAndRefresh(false, true, true, findFileByIoFile(projectRoot, true));
    patcher.consume(projectRoot);

    // Refresh project dir to have files under of the project.getBaseDir() visible to VFS.
    // Do it in a slower but reliable way.
    VfsUtil.markDirtyAndRefresh(false, true, true, findFileByIoFile(projectRoot, true));
  }

  public static void validateGradleProjectSource(@NotNull File srcRoot) {
    File settings = new File(srcRoot, FN_SETTINGS_GRADLE);
    File build = new File(srcRoot, FN_BUILD_GRADLE);
    File ktsSettings = new File(srcRoot, FN_SETTINGS_GRADLE_KTS);
    File ktsBuild = new File(srcRoot, FN_BUILD_GRADLE_KTS);
    File dclSettings = new File(srcRoot, FN_SETTINGS_GRADLE_DECLARATIVE);
    File dclBuild = new File(srcRoot, FN_BUILD_GRADLE_DECLARATIVE);
    TestCase.assertTrue("Couldn't find build.gradle(.kts|.dcl) or settings.gradle(.kts|dcl) in " + srcRoot.getPath(),
                        settings.exists() || build.exists() ||
                        ktsSettings.exists() || ktsBuild.exists() ||
                        dclSettings.exists() || dclBuild.exists());
  }

  public static void syncProject(@NotNull Project project,
                                 @NotNull GradleSyncInvoker.Request request,
                                 @NotNull Consumer<TestGradleSyncListener> check) throws InterruptedException {
    if (getProjectSystem(project).getSyncManager().isSyncInProgress()) {
      throw new IllegalStateException("Requesting sync while sync in progress");
    }
    TestGradleSyncListener syncListener = new TestGradleSyncListener();
    GradleSyncInvoker.getInstance().requestProjectSync(project, request, syncListener);
    syncListener.await();
    invokeAndWaitIfNeeded(null, () -> {
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
      return Unit.INSTANCE;
    });
    check.accept(syncListener);
  }

  public static void checkSyncStatus(@NotNull Project project,
                                     @NotNull TestGradleSyncListener syncListener) throws SyncIssuesPresentError {
    checkSyncStatus(project, syncListener, Collections.emptySet());
  }

  public static void checkSyncStatus(@NotNull Project project,
                                     @NotNull TestGradleSyncListener syncListener,
                                     @NotNull Set<Integer> ignoreSyncIssues) throws SyncIssuesPresentError {
    if (!syncListener.isSyncFinished() || syncFailed(syncListener)) {
      String cause =
        !syncListener.isSyncFinished() ? "<Timed out>" : isEmpty(syncListener.failureMessage) ? "<Unknown>" : syncListener.failureMessage;
      TestCase.fail(cause);
    }
    // Also fail the test if SyncIssues with type errors are present.
    List<IdeSyncIssue> errors =
      Arrays.stream(ModuleManager.getInstance(project).getModules())
        .flatMap(module -> SyncIssues.forModule(module).stream())
        .filter(it -> !ignoreSyncIssues.contains(it.getType()))
        .filter(syncIssueData -> syncIssueData.getSeverity() == SyncIssue.SEVERITY_ERROR).collect(Collectors.toList());
    String errorMessage = errors.stream().map(IdeSyncIssue::toString).collect(Collectors.joining("\n"));
    if (!errorMessage.isEmpty()) {
      throw new SyncIssuesPresentError(errorMessage, errors);
    }
  }

  public static boolean syncFailed(@NotNull TestGradleSyncListener syncListener) {
    return !syncListener.success || !Strings.isNullOrEmpty(syncListener.failureMessage);
  }

  public static void defaultPatchPreparedProject(@NotNull File projectRoot,
                                                 @NotNull ResolvedAgpVersionSoftwareEnvironment agpVersion,
                                                 @Nullable String ndkVersion,
                                                 boolean syncReady,
                                                 File... localRepos) throws IOException {
    preCreateDotGradle(projectRoot);
    // Update dependencies to latest, and possibly repository URL too if android.mavenRepoUrl is set
    internalUpdateToolingVersionsAndPaths(projectRoot, true, agpVersion, ndkVersion, Lists.newArrayList(localRepos), syncReady, null, null);
  }


  /**
   * Pre-creates .gradle directory under the project root to avoid it being asynchronously created by Gradle.
   */
  public static void preCreateDotGradle(@NotNull File projectRoot) {
    File dotGradle = new File(projectRoot, ".gradle");
    if (!dotGradle.exists()) {
      //noinspection ResultOfMethodCallIgnored
      dotGradle.mkdir();
    }
  }

  public static void overrideJdkTo(@NotNull String jdkPath) {
    @NotNull IdeSdks ideSdks = IdeSdks.getInstance();
    LOG.info("Using JDK from " + jdkPath);
    ideSdks.overrideJdkEnvVariable(jdkPath);
    assertTrue("Could not use JDK from " + jdkPath, ideSdks.isJdkEnvVariableValid());
  }

  public static void overrideJdkToCurrentJdk() {
    @NotNull IdeSdks ideSdks = IdeSdks.getInstance();
    Path jdkPath = ideSdks.getJdkPath();
    assertNotNull("Could not find path of current JDK", jdkPath);
    LOG.info("Using JDK from " + jdkPath);
    ideSdks.overrideJdkEnvVariable(jdkPath.toAbsolutePath().toString());
    assertTrue("Could not use JDK from " + jdkPath, ideSdks.isJdkEnvVariableValid());
  }

  public static void addJdk17ToTableButUseCurrent() {
    Sdk jdk = JavaSdk.getInstance().createJdk("jdk17", JdkConstants.INSTANCE.getJDK_17_PATH());
    ApplicationManager.getApplication().invokeAndWait(() -> SdkConfigurationUtil.addSdk(jdk));
    overrideJdkToCurrentJdk();
  }

  public static void restoreJdk() {
    IdeSdks.getInstance().cleanJdkEnvVariableInitialization();
  }
}
