/*
 * Copyright (C) 2026 The Android Open Source Project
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
package com.android.tools.idea.profilers;

import static com.android.tools.idea.profilers.profilingconfig.CpuProfilerConfigConverter.fromTechnologyToTaskType;

import com.android.ddmlib.AndroidDebugBridge;
import com.android.ddmlib.Client;
import com.android.ddmlib.IDevice;
import com.android.ide.common.gradle.Dependency;
import com.android.ide.common.repository.GoogleMavenArtifactId;
import com.android.tools.idea.codenavigation.CodeNavigator;
import com.android.tools.idea.codenavigation.IntelliJNavSource;
import com.android.tools.idea.flags.StudioFlags;
import com.android.tools.idea.flags.enums.PowerProfilerDisplayMode;
import com.android.tools.idea.profilers.analytics.StudioFeatureTracker;
import com.android.tools.idea.profilers.capture.unified.ProfilerVirtualFile;
import com.android.tools.idea.profilers.capture.unified.UnifiedProfilerFileEditor;
import com.android.tools.idea.profilers.leakcanary.LeakCanaryAiHandler;
import com.android.tools.idea.profilers.perfetto.traceconv.TraceconvBundler;
import com.android.tools.idea.profilers.perfetto.traceprocessor.TraceProcessorServiceImpl;
import com.android.tools.idea.profilers.profilingconfig.CpuProfilerConfigConverter;
import com.android.tools.idea.profilers.stacktrace.IntelliJNativeFrameSymbolizer;
import com.android.tools.idea.project.AndroidNotification;
import com.android.tools.idea.project.hyperlink.NotificationHyperlink;
import com.android.tools.idea.projectsystem.AndroidModuleSystem;
import com.android.tools.idea.projectsystem.DependencyType;
import com.android.tools.idea.projectsystem.ProjectSystemSyncManager;
import com.android.tools.idea.projectsystem.ProjectSystemUtil;
import com.android.tools.idea.projectsystem.RegisteredDependencyCompatibilityResult;
import com.android.tools.idea.projectsystem.RegisteredDependencyId;
import com.android.tools.idea.projectsystem.RegisteredDependencyQueryId;
import com.android.tools.idea.projectsystem.RegisteringModuleSystem;
import com.android.tools.idea.run.AndroidRunConfigurationBase;
import com.android.tools.idea.run.editor.ProfilerState;
import com.android.tools.idea.run.profiler.CpuProfilerConfig;
import com.android.tools.idea.run.profiler.CpuProfilerConfigsState;
import com.android.tools.idea.util.DependencyConfirmationDialog;
import com.android.tools.leakcanarylib.data.Leak;
import com.android.tools.nativeSymbolizer.NativeSymbolizer;
import com.android.tools.nativeSymbolizer.NativeSymbolizerKt;
import com.android.tools.nativeSymbolizer.SymbolFilesLocator;
import com.android.tools.profilers.FeatureConfig;
import com.android.tools.profilers.IdeProfilerServices;
import com.android.tools.profilers.Notification;
import com.android.tools.profilers.ProfilerPreferences;
import com.android.tools.profilers.analytics.FeatureTracker;
import com.android.tools.profilers.cpu.config.ProfilingConfiguration;
import com.android.tools.profilers.perfetto.traceprocessor.TraceProcessorService;
import com.android.tools.profilers.stacktrace.NativeFrameSymbolizer;
import com.android.tools.profilers.taskbased.home.selections.deviceprocesses.ProcessListModel;
import com.android.tools.profilers.tasks.ProfilerTaskType;
import com.google.common.annotations.VisibleForTesting;
import com.google.common.collect.ImmutableList;
import com.google.common.util.concurrent.ListenableFuture;
import com.intellij.execution.RunManager;
import com.intellij.execution.RunnerAndConfigurationSettings;
import com.intellij.execution.impl.EditConfigurationsDialog;
import com.intellij.ide.BrowserUtil;
import com.intellij.ide.actions.RevealFileAction;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileEditor.FileEditorOpenRequest;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.DoNotAskOption;
import com.intellij.openapi.ui.MessageDialogBuilder;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.Computable;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiClass;
import com.intellij.psi.search.ProjectScope;
import com.intellij.psi.search.searches.AllClassesSearch;
import com.intellij.util.Processor;
import com.intellij.util.Query;
import com.intellij.util.containers.ContainerUtil;
import java.io.File;
import java.io.FileOutputStream;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import kotlinx.coroutines.flow.Flow;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

public class IntellijProfilerServices implements IdeProfilerServices, Disposable {

  /** Stable identifier for the "reveal in file manager" hyperlink shown in the export success notification. */
  @VisibleForTesting static final String REVEAL_FILE_HYPERLINK_ID = "reveal.file";

  private static Logger getLogger() {
    return Logger.getInstance(IntellijProfilerServices.class);
  }

  @NotNull private final SymbolFilesLocator mySymbolLocator;
  @NotNull private final MappingFilesLocator myMappingLocator;
  private final CodeNavigator myCodeNavigator;
  @NotNull private final NativeFrameSymbolizer myNativeSymbolizer;
  private final StudioFeatureTracker myFeatureTracker;

  @NotNull private final Project myProject;
  @NotNull private final IntellijProfilerPreferences myPersistentPreferences;
  @NotNull private final TemporaryProfilerPreferences myTemporaryPreferences;

  public IntellijProfilerServices(@NotNull Project project,
                                  @NotNull SymbolFilesLocator symbolLocator,
                                  @NotNull MappingFilesLocator mappingLocator) {
    myProject = project;
    myFeatureTracker = new StudioFeatureTracker(myProject);

    mySymbolLocator = symbolLocator;
    myMappingLocator = mappingLocator;

    NativeSymbolizer nativeSymbolizer = NativeSymbolizerKt.createNativeSymbolizer(mySymbolLocator);
    Disposer.register(this, nativeSymbolizer::stop);
    myNativeSymbolizer = new IntelliJNativeFrameSymbolizer(nativeSymbolizer);
    myPersistentPreferences = new IntellijProfilerPreferences();
    myTemporaryPreferences = new TemporaryProfilerPreferences();

    myCodeNavigator = new CodeNavigator(new IntelliJNavSource(project, nativeSymbolizer),
                                        CodeNavigator.Companion.getApplicationExecutor());
    myCodeNavigator.addListener(location -> myFeatureTracker.trackNavigateToCode());
    ProjectManager projectManager = ProjectManager.getInstance();
    projectManager.addProjectManagerListener(project, new UnifiedProfilerExitHandler());
  }

  @Override
  public void dispose() {
    // Dispose logic handled in constructor.
  }

  @NotNull
  @Override
  public Executor getMainExecutor() {
    return ApplicationManager.getApplication()::invokeLater;
  }

  @NotNull
  @Override
  public Executor getPoolExecutor() {
    return ApplicationManager.getApplication()::executeOnPooledThread;
  }

  @Override
  public Set<String> getAllProjectClasses() {
    Query<PsiClass> query = AllClassesSearch.search(ProjectScope.getProjectScope(myProject), myProject);

    Set<String> classNames = new HashSet<>();
    query.asIterable().forEach(aClass -> {
      classNames.add(aClass.getQualifiedName());
    });
    return classNames;
  }

  @Override
  public void saveFile(@NotNull File file, @NotNull Consumer<FileOutputStream> fileOutputStreamConsumer, @Nullable Runnable postRunnable) {
    File parentDir = file.getParentFile();
    // Re-check isDirectory() after mkdirs() so that a directory created concurrently by another thread is not treated as a failure.
    if (parentDir != null && !parentDir.isDirectory() && !parentDir.mkdirs() && !parentDir.isDirectory()) {
      getLogger().warn("Could not create parent directory at: " + parentDir.getPath());
      showExportErrorNotification("Could not create directory: " + StringUtil.escapeXmlEntities(parentDir.getPath()));
      return;
    }

    try (FileOutputStream fos = new FileOutputStream(file)) {
      fileOutputStreamConsumer.accept(fos);
    }
    catch (ProcessCanceledException pce) {
      throw pce;
    }
    catch (Exception e) {
      if (e instanceof CancellationException || e.getCause() instanceof ProcessCanceledException) {
        getLogger().info("Export cancelled for: " + file.getPath());
        return;
      }
      getLogger().warn("Failed to export recording to: " + file.getPath(), e);
      // Opening the stream already truncated any previous content, so remove the empty or partially written file.
      FileUtil.delete(file);
      String errorMsg = e.getLocalizedMessage();
      String suffix = StringUtil.isNotEmpty(errorMsg) ? ": " + StringUtil.escapeXmlEntities(errorMsg) : "";
      showExportErrorNotification("Failed to export recording to " + StringUtil.escapeXmlEntities(file.getName()) + suffix);
      return;
    }

    VirtualFile virtualFile = VfsUtil.findFileByIoFile(file, true);
    if (virtualFile != null) {
      virtualFile.refresh(true, false, postRunnable);
    }

    getLogger().info("Successfully exported recording to: " + file.getPath());
    showExportSuccessNotification(file);
  }

  private void showExportSuccessNotification(@NotNull File file) {
    // The balloon content is rendered as HTML, so any dynamic text has to be escaped.
    String message = "Exported recording to " + StringUtil.escapeXmlEntities(file.getName());
    if (RevealFileAction.isSupported()) {
      AndroidNotification.getInstance(myProject)
        .showBalloon("Export Successful", message, NotificationType.INFORMATION, AndroidNotification.BALLOON_GROUP, true,
                     createRevealHyperlink(file));
    }
    else {
      AndroidNotification.getInstance(myProject)
        .showBalloon("Export Successful", message, NotificationType.INFORMATION, AndroidNotification.BALLOON_GROUP);
    }
  }

  /**
   * Creates the hyperlink that reveals {@code file} in the platform file manager.
   *
   * <p>The hyperlink is identified by a stable id rather than the file path, because the id is embedded into an HTML href and compared
   * back verbatim by {@link com.android.tools.idea.ui.CustomNotificationListener}.
   */
  @VisibleForTesting
  @NotNull
  NotificationHyperlink createRevealHyperlink(@NotNull File file) {
    return new NotificationHyperlink(REVEAL_FILE_HYPERLINK_ID, RevealFileAction.getActionName()) {
      @Override
      protected void execute(@NotNull Project project) {
        RevealFileAction.openFile(file);
      }
    };
  }

  private void showExportErrorNotification(@NotNull String message) {
    AndroidNotification.getInstance(myProject)
      .showBalloon("Export Failed", message, NotificationType.ERROR, AndroidNotification.BALLOON_GROUP);
  }

  /**
   * Opens a trace file in the IDE, using FileEditorManager.
   * @param file The physical file on disk to be opened.
   * @return true to indicate the open request was successfully initiated.
   */
  @Override
  public boolean openTraceFile(@NotNull File file) {
    ApplicationManager.getApplication().executeOnPooledThread(() -> {
      if (ApplicationManager.getApplication() == null || myProject.isDisposed()) {
        return;
      }
      VirtualFile virtualFile = VfsUtil.findFileByIoFile(file, true);
      if (virtualFile != null) {
        ApplicationManager.getApplication().invokeLater(() -> {
          if (myProject.isDisposed()) {
            return;
          }
          FileEditorManager.getInstance(myProject).requestOpenFile(virtualFile, FileEditorOpenRequest.withFocus(true));
        });
      }
    });
    return true;
  }

  @NotNull
  @Override
  public NativeFrameSymbolizer getNativeFrameSymbolizer() {
    return myNativeSymbolizer;
  }

  @NotNull
  @Override
  public CodeNavigator getCodeNavigator() {
    return myCodeNavigator;
  }

  @NotNull
  @Override
  public FeatureTracker getFeatureTracker() {
    return myFeatureTracker;
  }

  /**
   * Note - this opens the Run Configuration dialog which is modal and blocking until the dialog closes.
   */
  @Override
  public void enableAdvancedProfiling() {
    // Attempts to find the AndroidRunConfiguration to enable the profiler state validation.
    AndroidRunConfigurationBase androidConfiguration = null;
    RunManager runManager = RunManager.getInstance(myProject);
    if (runManager != null) {
      RunnerAndConfigurationSettings configurationSettings = runManager.getSelectedConfiguration();
      if (configurationSettings != null && configurationSettings.getConfiguration() instanceof AndroidRunConfigurationBase) {
        androidConfiguration = (AndroidRunConfigurationBase)configurationSettings.getConfiguration();
        androidConfiguration.getProfilerState().setCheckAdvancedProfiling(true);
      }
    }

    EditConfigurationsDialog dialog = new EditConfigurationsDialog(myProject);
    dialog.show();

    if (androidConfiguration != null) {
      androidConfiguration.getProfilerState().setCheckAdvancedProfiling(false);
    }
  }

  @NotNull
  @Override
  public FeatureConfig getFeatureConfig() {
    return new FeatureConfigProd();
  }

  @NotNull
  @Override
  public ProfilerPreferences getTemporaryProfilerPreferences() {
    return myTemporaryPreferences;
  }

  @NotNull
  @Override
  public ProfilerPreferences getPersistentProfilerPreferences() {
    return myPersistentPreferences;
  }

  @Override
  public void openYesNoDialog(String message, String title, Runnable yesCallback, Runnable noCallback) {
    int dialogResult = Messages.showYesNoDialog(myProject, message, title, Messages.getWarningIcon());
    (dialogResult == Messages.YES ? yesCallback : noCallback).run();
  }

  @Override
  public boolean openOkCancelDialog(@NotNull String message, @NotNull String title, @NotNull Consumer<Boolean> doNotShowSettingSaver) {
    return MessageDialogBuilder.okCancel(title, message).icon(Messages.getInformationIcon()).doNotAsk(
      new DoNotAskOption.Adapter() {
        @Override
        public void rememberChoice(boolean isSelected, int exitCode) {
          doNotShowSettingSaver.accept(isSelected);
        }

        @NotNull
        @Override
        public String getDoNotShowMessage() {
          return "Do not show again";
        }
      }).ask(myProject); // ask() returns true if user selects "OK", false if "Cancel"
  }

  @Override
  @Nullable
  public <T> T openListBoxChooserDialog(@NotNull String title,
                                        @Nullable String message,
                                        @NotNull List<T> options,
                                        @NotNull Function<T, String> listBoxPresentationAdapter) {

    AtomicReference<T> selectedValue = new AtomicReference<>();
    Supplier<T> dialog = () -> {
      ListBoxChooserDialog<T> listBoxDialog = new ListBoxChooserDialog<>(title, message, options, listBoxPresentationAdapter);
      listBoxDialog.show();
      return listBoxDialog.getExitCode() != DialogWrapper.OK_EXIT_CODE ? null : listBoxDialog.getSelectedValue();
    };
    // Check if we are on a thread that is able to dispatch ui events. If we are show the dialog, otherwise invoke the dialog later.
    if (SwingUtilities.isEventDispatchThread()) {
      selectedValue.set(dialog.get());
    }
    else {
      // Object to control communication between the render thread and the capture thread.
      CountDownLatch latch = new CountDownLatch(1);
      try {
        // Tell UI thread that we want to show a dialog then block capture thread
        // until user has made a selection.
        ApplicationManager.getApplication().invokeLater(() -> {
          selectedValue.set(dialog.get());
          latch.countDown();
        });
        //noinspection WaitNotInLoop
        latch.await();
      }
      catch (InterruptedException ex) {
        // If our wait was interrupted continue.
      }
    }
    return selectedValue.get();
  }

  /**
   * Gets a {@link List} of directories containing the symbol files corresponding to the architecture of the session currently selected.
   */
  @NotNull
  @Override
  @Unmodifiable
  public List<String> getNativeSymbolsDirectories() {
    String arch = myCodeNavigator.getCpuArchSource().get();
    Collection<File> dirs = mySymbolLocator.getDirectories(arch);
    return ContainerUtil.map(dirs, file -> file.getAbsolutePath());
  }

  @Override
  public List<ProfilingConfiguration> getUserCpuProfilerConfigs(int apiLevel) {
    CpuProfilerConfigsState configsState = CpuProfilerConfigsState.getInstance(myProject);
    return CpuProfilerConfigConverter.toProfilingConfiguration(configsState.getUserConfigs(), apiLevel);
  }

  @Override
  public List<ProfilingConfiguration> getTaskCpuProfilerConfigs(int apiLevel) {
    CpuProfilerConfigsState configsState = CpuProfilerConfigsState.getInstance(myProject);
    List<ProfilingConfiguration> configs = CpuProfilerConfigConverter.toProfilingConfiguration(configsState.getSavedTaskConfigsIfPresentOrDefault(), apiLevel);
    if (!StudioFlags.PROFILER_LEAKCANARY.get()) {
      return ContainerUtil.filter(configs, c -> c.getTraceType() != ProfilingConfiguration.TraceType.LEAKCANARY);
    }
    return configs;
  }

  @Override
  public List<ProfilingConfiguration> getDefaultCpuProfilerConfigs(int apiLevel) {
    return CpuProfilerConfigConverter.toProfilingConfiguration(CpuProfilerConfigsState.getDefaultConfigs(), apiLevel);
  }

  @Override
  public void enableStartupTask(@NotNull ProfilerTaskType taskType) {
    // This method should only be called by tasks that can be run on startup.
    assert (isTaskSupportedOnStartup(taskType));

    RunManager runManager = RunManager.getInstance(myProject);
    if (runManager != null) {
      RunnerAndConfigurationSettings configurationSettings = runManager.getSelectedConfiguration();
      if (configurationSettings != null &&
          configurationSettings.getConfiguration() instanceof AndroidRunConfigurationBase androidConfiguration) {
        ProfilerState profilerState = androidConfiguration.getProfilerState();
        // Disable/reset all startup profiling configurations before setting one.
        profilerState.disableStartupProfiling();

        profilerState.STARTUP_PROFILING_ENABLED = true;
        if (taskType == ProfilerTaskType.NATIVE_ALLOCATIONS) {
          profilerState.STARTUP_NATIVE_MEMORY_PROFILING_ENABLED = true;
        }
        else {
          profilerState.STARTUP_CPU_PROFILING_ENABLED = true;
          profilerState.STARTUP_CPU_PROFILING_CONFIGURATION_NAME =
            CpuProfilerConfigConverter.fromTaskTypeToConfigName(taskType);
        }
      }
    }
  }

  @Override
  public void clearStartupTaskConfigs() {
    RunManager runManager = RunManager.getInstance(myProject);
    if (runManager != null) {
      RunnerAndConfigurationSettings configurationSettings = runManager.getSelectedConfiguration();
      if (configurationSettings != null &&
          configurationSettings.getConfiguration() instanceof AndroidRunConfigurationBase) {
        AndroidRunConfigurationBase androidConfiguration = (AndroidRunConfigurationBase)configurationSettings.getConfiguration();
        ProfilerState profilerState = androidConfiguration.getProfilerState();
        // Disable/reset all startup profiling configurations before setting one.
        profilerState.disableStartupProfiling();
      }
    }
  }

  @Override
  public boolean isTaskSupportedOnStartup(@NotNull ProfilerTaskType taskType) {
    // The CpuProfilerConfig technologies are the only profiling configurations allowed to be performed on startup.
    return Arrays.stream(CpuProfilerConfig.Technology.values()).anyMatch(value -> fromTechnologyToTaskType(value) == taskType);
  }

  @Override
  public void closeTaskTab(@NotNull ProfilerTaskType taskType) {
    // used by unifiedProfiler
    // Close the recording tab and show the preview in a new tab in the code editor space.
    AndroidProfilerToolWindow profilerToolWindow = AndroidProfilerToolWindowFactory.getProfilerToolWindow(myProject);
    if (profilerToolWindow != null) {
      profilerToolWindow.closeTaskTab(taskType);
    }
  }

  @Override
  public boolean isNativeProfilingConfigurationPreferred() {
    // File extensions that we consider native. We can add more later if we feel that's necessary.
    ImmutableList<String> nativeExtensions = ImmutableList.of("c", "cc", "cpp", "cxx", "c++", "h", "hh", "hpp", "hxx", "h++");
    // If the user is viewing at least one (IntelliJ allows the user to view multiple files at the same time) native file,
    // we want to give preference to a native CPU profiling configuration.
    return Arrays.stream(FileEditorManager.getInstance(myProject).getSelectedFiles())
      .anyMatch(file -> {
        String extension = file.getExtension();
        return extension != null && nativeExtensions.contains(StringUtil.toLowerCase(extension));
      });
  }

  @NotNull
  @Override
  public CompletableFuture<Boolean> addDependency(@NotNull GoogleMavenArtifactId artifact, @NotNull DependencyType dependencyType) {
    CompletableFuture<Boolean> future = new CompletableFuture<>();
    ApplicationManager.getApplication().invokeLater(() -> {
      AndroidRunConfigurationBase androidConfiguration = getAndroidRunConfiguration();
      Module module = androidConfiguration != null ? androidConfiguration.getConfigurationModule().getModule() : null;

      if (module != null && canRegisterDependency(module)) {
        if (!isDependencyPresent(module, artifact)) {
          addDependencyWithConfirmationDialog(module, artifact, dependencyType, future);
        } else {
          future.complete(true);
        }
      } else {
        future.complete(false);
      }
    });
    return future;
  }

  @Nullable
  private AndroidRunConfigurationBase getAndroidRunConfiguration() {
    RunManager runManager = RunManager.getInstance(myProject);
    if (runManager != null) {
      RunnerAndConfigurationSettings configurationSettings = runManager.getSelectedConfiguration();
      if (configurationSettings != null &&
          configurationSettings.getConfiguration() instanceof AndroidRunConfigurationBase androidConfiguration) {
        return androidConfiguration;
      }
    }
    return null;
  }

  private boolean canRegisterDependency(@NotNull Module module) {
    AndroidModuleSystem moduleSystem = ProjectSystemUtil.getModuleSystem(module);
    return moduleSystem.getRegisteringModuleSystem() != null;
  }

  private boolean isDependencyPresent(@NotNull Module module, @NotNull GoogleMavenArtifactId artifact) {
    AndroidModuleSystem moduleSystem = ProjectSystemUtil.getModuleSystem(module);
    try {
      return moduleSystem.hasResolvedDependency(artifact);
    }
    catch (Exception e) {
      getLogger().warn("Failed to check for resolved dependency", e);
    }
    return false;
  }

  /**
   * Shows a confirmation dialog to the user before adding a dependency.
   * Uses {@link DependencyConfirmationDialog} which mimics the Firebase assistant UI.
   */
  private void addDependencyWithConfirmationDialog(Module module, GoogleMavenArtifactId artifact, DependencyType dependencyType, CompletableFuture<Boolean> future) {
    if (artifact == GoogleMavenArtifactId.LEAKCANARY) {
      getFeatureTracker().trackLeakCanaryAutoInjectPopup();
    }

    try {
      AndroidModuleSystem moduleSystem = ProjectSystemUtil.getModuleSystem(module);
      RegisteringModuleSystem<@NotNull RegisteredDependencyQueryId, @NotNull RegisteredDependencyId> registeringModuleSystem =
          moduleSystem.getRegisteringModuleSystem();
      if (registeringModuleSystem != null) {
        // 1. Run a non-blocking background task with a progress bar in the IDE status bar
        Task.Backgroundable task = new Task.Backgroundable(myProject, "Resolving Dependency Version...", true) {
          @Override
          public void run(@NotNull ProgressIndicator indicator) {
            try {
              // 2. Get the unresolved ID (which contains the '+' version fallback)
              RegisteredDependencyId unresolvedId = ApplicationManager.getApplication().runReadAction(
                  (Computable<RegisteredDependencyId>) () -> registeringModuleSystem.getRegisteredDependencyId(artifact)
              );

              // 3. Force the project system to analyze it. This safely resolves the '+' to a concrete version via the background index fetch!
              ListenableFuture<RegisteredDependencyCompatibilityResult<RegisteredDependencyId>> compatibilityFuture =
                  registeringModuleSystem.analyzeDependencyCompatibility(List.of(unresolvedId));

              RegisteredDependencyId tempResolvedId;
              if (compatibilityFuture != null) {
                RegisteredDependencyCompatibilityResult<RegisteredDependencyId> result;
                try {
                  final long timeoutSeconds = 10;
                  final long pollIntervalMs = 100;

                  long startTimeNs = System.nanoTime();
                  long timeoutNs = TimeUnit.SECONDS.toNanos(timeoutSeconds);

                  // Poll the future, allowing the user to cancel the progress bar
                  while (!compatibilityFuture.isDone()) {
                    indicator.checkCanceled();

                    // Use a 10-second timeout to prevent hanging on bad network
                    if (System.nanoTime() - startTimeNs > timeoutNs) {
                      throw new TimeoutException("Compatibility analysis timed out after " + timeoutSeconds + " seconds.");
                    }
                    try {
                      compatibilityFuture.get(pollIntervalMs, TimeUnit.MILLISECONDS);
                    } catch (TimeoutException ignored) {
                      // Expected during polling. Keep looping.
                    }
                  }
                  result = compatibilityFuture.get();

                  // 4. Extract the concrete, resolved ID if available
                  if (result.getCompatible().containsKey(unresolvedId)) {
                    tempResolvedId = result.getCompatible().get(unresolvedId);
                    getLogger().info("Successfully resolved " + artifact + " to concrete version: " + tempResolvedId);
                  } else {
                    tempResolvedId = unresolvedId;
                    getLogger().warn("Failed to resolve exact version for " + artifact + ". Falling back to dynamic version.");
                  }
                } catch (ProcessCanceledException pce) {
                  // Handled correctly, complete future as false to safely abort the injection process
                  compatibilityFuture.cancel(true);
                  getLogger().info("User canceled dependency injection for " + artifact);
                  future.complete(false);
                  throw pce; // Rethrow to let IntelliJ ProgressManager know the task was canceled
                } catch (TimeoutException timeoutEx) {
                  compatibilityFuture.cancel(true);
                  tempResolvedId = unresolvedId;
                  getLogger().warn("Network timeout resolving " + artifact + ". Falling back to dynamic version.");
                } catch (Exception ex) {
                  compatibilityFuture.cancel(true);
                  if (ex instanceof InterruptedException) {
                    Thread.currentThread().interrupt(); // Restore interrupt status
                  }
                  tempResolvedId = unresolvedId;
                  getLogger().warn("Exception resolving " + artifact + ". Falling back to dynamic version.", ex);
                }
              } else {
                // Fallback for tests or unexpected mock behaviors where the future is null
                tempResolvedId = unresolvedId;
                getLogger().warn("Compatibility analysis returned null future. Falling back to dynamic version.");
              }

              RegisteredDependencyId finalResolvedId = tempResolvedId;

              // Fallback to extract preview versions (e.g. alphas) specifically for LeakCanary since analyzeDependencyCompatibility filters them out.
              // We restrict this reflection hack ONLY to the studio-leakcanary artifact to prevent breaking other generic ProjectSystem callers.
              if (artifact == GoogleMavenArtifactId.LEAKCANARY && finalResolvedId.toString().endsWith(":+")) {
                try {
                  Class<?> repoManagerClass = Class.forName("com.android.tools.idea.gradle.repositories.RepositoryUrlManager");
                  Object repoManager = repoManagerClass.getMethod("get").invoke(null);
                  Object versionString = repoManagerClass.getMethod("getLibraryRevision", String.class, String.class, java.util.function.Predicate.class, boolean.class, java.nio.file.FileSystem.class)
                      .invoke(repoManager, artifact.getMavenGroupId(), artifact.getMavenArtifactId(), null, true, java.nio.file.FileSystems.getDefault());

                  if (versionString != null) {
                    // Update both the UI string AND the backend injected ID to ensure they match (Addressing code review feedback)
                    final String resolvedCoordinate = artifact.getMavenGroupId() + ":" + artifact.getMavenArtifactId() + ":" + versionString;
                    try {
                      Dependency dependencyObj = Dependency.parse(resolvedCoordinate);

                      java.lang.reflect.Constructor<?> constructor = unresolvedId.getClass().getDeclaredConstructor(Dependency.class);
                      constructor.setAccessible(true);
                      finalResolvedId = (RegisteredDependencyId) constructor.newInstance(dependencyObj);
                    } catch (Exception innerE) {
                      getLogger().warn("Failed to reflectively create exact version for LeakCanary. Falling back to dynamic version.", innerE);
                      finalResolvedId = unresolvedId;
                    }
                  }
                } catch (Exception ignored) {
                  // If reflection fails (e.g., method signature changes), silently swallow the exception and fall back to the '+' version.
                }
              }

              final RegisteredDependencyId dependencyIdToInject = finalResolvedId;
              final String finalCoordinateForUi = dependencyIdToInject.toString();

              // 5. Safely inject the concrete version on the UI thread
              ApplicationManager.getApplication().invokeLater(() -> {
                try {
                  if (myProject.isDisposed()) {
                    future.complete(false);
                    return;
                  }

                  if (showConfirmationDialog(module, artifact, dependencyType, finalCoordinateForUi)) {
                    WriteCommandAction.runWriteCommandAction(myProject, "Add " + artifact.toString(), null, () -> {
                      registeringModuleSystem.registerDependency(dependencyIdToInject, dependencyType); // Use dependencyIdToInject!
                    });

                    ProjectSystemSyncManager syncManager = ProjectSystemUtil.getSyncManager(myProject);
                    ListenableFuture<ProjectSystemSyncManager.SyncResult> syncResult = syncManager.requestSyncProject(ProjectSystemSyncManager.SyncReason.PROJECT_MODIFIED);

                    syncResult.addListener(() -> {
                      try {
                        future.complete(syncResult.get().isSuccessful());
                      }
                      catch (Exception e) {
                        getLogger().warn("Sync failed or interrupted", e);
                        AndroidNotification.getInstance(myProject).showBalloon(
                          artifact.getMavenArtifactId(),
                          "Failed to sync project after adding " + artifact + " dependency.",
                          NotificationType.WARNING
                        );
                        future.complete(false);
                      }
                    }, command -> command.run());
                  } else {
                    future.complete(false);
                  }
                } catch (Exception e) {
                  getLogger().error("Failed to inject dependency on UI thread", e);
                  future.complete(false);
                }
              }, ModalityState.defaultModalityState());
            } catch (ProcessCanceledException pce) {
              future.complete(false);
              throw pce;
            } catch (Exception ex) {
              getLogger().error("Error resolving dependency version for " + artifact, ex);
              future.complete(false);
            }
          }
        };
        if (ApplicationManager.getApplication().isUnitTestMode()) {
          task.run(new EmptyProgressIndicator());
        } else {
          ProgressManager.getInstance().run(task);
        }
      } else {
        future.complete(false);
      }
    }
    catch (Exception e) {
      getLogger().error(e);
      AndroidNotification.getInstance(myProject).showBalloon(
          artifact.getMavenArtifactId(),
          "Failed to add dependency: " + e.getMessage(),
          NotificationType.WARNING
      );
      future.complete(false);
    }
  }
  @VisibleForTesting
  protected boolean showConfirmationDialog(Module module, GoogleMavenArtifactId artifact, DependencyType dependencyType, @Nullable String resolvedCoordinate) {
    DependencyConfirmationDialog dialog = new DependencyConfirmationDialog(myProject, module, artifact, dependencyType, resolvedCoordinate);
    return dialog.showAndGet();
  }

  @Override
  public int getNativeAllocationsMemorySamplingRate() {

    if (getFeatureConfig().isTaskBasedUxEnabled()) {
      // For task based UX, get native memory sampling rate from task configurations.
      CpuProfilerConfigsState configsState = CpuProfilerConfigsState.getInstance(myProject);
      return configsState.getNativeAllocationsConfigForTaskConfig().getSamplingRateBytes();
    }

    RunManager runManager = RunManager.getInstance(myProject);
    if (runManager != null) {
      RunnerAndConfigurationSettings configurationSettings = runManager.getSelectedConfiguration();
      if (configurationSettings != null && configurationSettings.getConfiguration() instanceof AndroidRunConfigurationBase) {
        AndroidRunConfigurationBase runConfig = (AndroidRunConfigurationBase)configurationSettings.getConfiguration();
        return runConfig.getProfilerState().NATIVE_MEMORY_SAMPLE_RATE_BYTES;
      }
    }
    return ProfilerState.DEFAULT_NATIVE_MEMORY_SAMPLE_RATE_BYTES;
  }

  @Override
  public void showNotification(@NotNull Notification notification) {
    NotificationType type = null;

    switch (notification.getSeverity()) {
      case INFO:
        type = NotificationType.INFORMATION;
        break;
      case WARNING:
        type = NotificationType.WARNING;
        break;
      case ERROR:
        type = NotificationType.ERROR;
        break;
    }

    Notification.UrlData urlData = notification.getUrlData();
    if (urlData != null) {
      NotificationHyperlink hyperlink = new NotificationHyperlink(urlData.getUrl(), urlData.getText()) {
        protected void execute(@NotNull Project project) {
          BrowserUtil.browse(getUrl());
        }
      };
      AndroidNotification.getInstance(myProject)
        .showBalloon(notification.getTitle(), notification.getText(), type, AndroidNotification.BALLOON_GROUP, false,
                     hyperlink);
    }
    else {
      AndroidNotification.getInstance(myProject)
        .showBalloon(notification.getTitle(), notification.getText(), type, AndroidNotification.BALLOON_GROUP);
    }
  }

  @NotNull
  @Override
  public TraceProcessorService getTraceProcessorService() {
    return TraceProcessorServiceImpl.getInstance();
  }


  @Override
  public boolean isDebuggerAttached(@NotNull String deviceId, int pid) {
    AndroidDebugBridge bridge = AndroidDebugBridge.getBridge();
    if (bridge != null) {
      for (IDevice device : bridge.getDevices()) {
        if (deviceId.equals(device.getSerialNumber())) {
          for (Client client : device.getClients()) {
            if (client.getClientData().getPid() == pid) {
              return client.isDebuggerAttached();
            }
          }
          return false; // Break out if the device was found but PID was not.
        }
      }
    }
    return false;
  }

  @Override
  public void buildAndLaunchAction(boolean profileableMode, ProcessListModel.@NotNull ProfilerDeviceSelection device) {
    ProfilerBuildAndLaunch.buildAndLaunchAction(myProject, profileableMode, device);
  }

  @Override
  public void analyzeLeakWithStudioBot(@NotNull String rawTrace, @Nullable Leak leak) {
    LeakCanaryAiHandler.getInstance(myProject).analyzeLeakWithStudioBot(rawTrace, leak);
  }

  @Override
  public boolean isPccApp(@NotNull String packageName) {
    return ApplicationManager.getApplication().runReadAction((Computable<Boolean>) () -> {
      for (com.intellij.openapi.module.Module module : com.intellij.openapi.module.ModuleManager.getInstance(myProject).getModules()) {
        try {
          com.android.tools.idea.model.MergedManifestSnapshot manifest =
            com.android.tools.idea.model.MergedManifestManager.getSnapshot(module);
          if (manifest == null) continue;
          if (!packageName.equals(manifest.getPackage())) continue;

          org.w3c.dom.Document document = manifest.getDocument();
          if (document == null) continue;
          org.w3c.dom.NodeList elements = document.getElementsByTagName("*");
          for (int i = 0; i < elements.getLength(); i++) {
            org.w3c.dom.Node child = elements.item(i);
            if (child instanceof org.w3c.dom.Element) {
              org.w3c.dom.Element component = (org.w3c.dom.Element) child;
              String pcc = component.getAttributeNS("http://schemas.android.com/apk/res/android", "privateComputeCore");
              String isPccProcess = component.getAttributeNS("http://schemas.android.com/apk/res/android", "isPrivateComputeCoreProcess");
              if ("true".equals(pcc) || "true".equals(isPccProcess)) {
                return true;
              }
            }
          }
        } catch (Exception e) {
          getLogger().warn("Failed to check manifest for PCC components in module: " + module.getName(), e);
        }
      }
      return false;
    });
  }

  @NotNull
  @Override
  public Flow<String> fetchLeakInsight(@NotNull String rawTrace) {
    return LeakCanaryAiHandler.fetchLeakInsight(myProject, rawTrace);
  }

  @NotNull
  @Override
  @Unmodifiable
  public Map<String, String> getProguardMappings() {
    return myMappingLocator.getMappings();
  }

  @Override
  public void showAiOnboarding() {
    ProfilerAiUtils.showAiOnboarding(myProject);
  }

  @Override
  public boolean isAiAvailable() {
    return ProfilerAiUtils.isAiAvailable();
  }

  @Nullable
  @Override
  public File symbolizeAndDeobfuscateTrace(@NotNull File traceFile,
                                          @NotNull List<String> symbolDirs,
                                          @NotNull Map<String, String> proguardMaps) {
    return TraceconvBundler.bundle(traceFile, symbolDirs, proguardMaps);
  }
  /**
   * Implementation of {@link FeatureConfig} with values used in production.
   */
  @VisibleForTesting
  public static class FeatureConfigProd implements FeatureConfig {
    @Override
    public boolean isLeakCanaryOccurrencesEnabled() {
      return StudioFlags.PROFILER_LEAKCANARY_OCCURRENCES.get();
    }

    @Override
    public boolean isMemoryCSVExportEnabled() {
      return StudioFlags.PROFILER_MEMORY_CSV_EXPORT.get();
    }

    @Override
    public boolean isPerformanceMonitoringEnabled() {
      return StudioFlags.PROFILER_PERFORMANCE_MONITORING.get();
    }

    @Override
    public boolean isCallstackSampleTraceInEditorEnabled() {
      return StudioFlags.PROFILER_CALLSTACK_SAMPLE_TRACE_IN_EDITOR.get();
    }

    @Override
    public boolean isHeapDumpTraceInEditorEnabled() {
      return StudioFlags.PROFILER_HEAP_DUMP_TRACE_IN_EDITOR.get();
    }

    @Override
    public boolean isNativeAllocationsTraceInEditorEnabled() {
      return StudioFlags.PROFILER_NATIVE_ALLOCATIONS_TRACE_IN_EDITOR.get();
    }

    @Override
    public boolean isJavaKotlinAllocationsLegacyTraceInEditorEnabled() {
      return StudioFlags.PROFILER_JAVA_KOTLIN_ALLOCATIONS_LEGACY_TRACE_IN_EDITOR.get();
    }

    @Override
    public boolean isTestingModeEnabled() {
      return StudioFlags.PROFILER_TESTING_MODE.get();
    }

    @Override
    public PowerProfilerDisplayMode getSystemTracePowerProfilerDisplayMode() {
      return StudioFlags.PROFILER_SYSTEM_TRACE_POWER_PROFILER_DISPLAY_MODE.get();
    }

    @Override
    public boolean isTaskBasedUxEnabled() {
      return StudioFlags.PROFILER_TASK_BASED_UX.get();
    }

    @Override
    public boolean isLiveTelemetryInEditorEnabled() {
      return StudioFlags.PROFILER_LIVE_TELEMETRY_IN_EDITOR.get();
    }

    @Override
    public boolean isJavaKotlinAllocationsInEditorEnabled() {
      return StudioFlags.PROFILER_JAVA_KOTLIN_ALLOCATIONS_IN_EDITOR.get();
    }

    @Override
    public boolean isLeakCanaryInEditorEnabled() {
      return StudioFlags.PROFILER_LEAKCANARY_IN_EDITOR.get();
    }

    @Override
    public boolean isTraceboxEnabled() {
      return StudioFlags.PROFILER_TRACEBOX.get();
    }

    @Override
    public boolean isLeakCanaryEnabled() {
      return StudioFlags.PROFILER_LEAKCANARY.get();
    }

    @Override
    public boolean isLeakCanaryStudioBotEnabled() {
      return StudioFlags.PROFILER_LEAKCANARY_STUDIOBOT.get();
    }

    @Override
    public boolean isUseTraceProcessorForHprofEnabled() {
      return StudioFlags.PROFILER_USE_TRACEPROCESSOR_FOR_HPROF.get();
    }

    @Override
    public boolean isSystemTraceInEditorEnabled() {
      return StudioFlags.PROFILER_SYSTEM_TRACE_IN_EDITOR.get();
    }

    @Override
    public boolean isMethodTraceInEditorEnabled() {
      return StudioFlags.PROFILER_METHOD_TRACE_IN_EDITOR.get();
    }

    @Override
    public boolean isProfilerHomeTabV2Enabled() {
      return StudioFlags.PROFILER_HOME_TAB_V2.get();
    }

    @Override
    public boolean isDeobfuscationForNativeAllocationsEnabled() {
      return StudioFlags.PROFILER_DEOBFUSCATION_FOR_NATIVE_ALLOCATIONS.get();
    }
  }

  /**
   * Returns the count of all active profiler file editor tabs currently open across all editor windows.
   */
  @Override
  public int getProfilerTabsCount() {
    if (myProject == null || myProject.isDisposed()) {
      return 0;
    }
    FileEditorManager fileEditorManager = FileEditorManager.getInstance(myProject);
    if (fileEditorManager == null) {
      return 0;
    }
    int profilerTabsCount = 0;
    for (FileEditor editor : fileEditorManager.getAllEditors()) {
      if (editor instanceof UnifiedProfilerFileEditor) {
        profilerTabsCount++;
      }
    }
    return profilerTabsCount;
  }

  /**
   * Returns true if there is an active editor tab open for a live profiling session.
   */
  @Override
  public boolean getHasLiveProfilerTab() {
    if (myProject == null || myProject.isDisposed()) {
      return false;
    }
    FileEditorManager fileEditorManager = FileEditorManager.getInstance(myProject);
    if (fileEditorManager == null) {
      return false;
    }
    for (FileEditor editor : fileEditorManager.getAllEditors()) {
      if (editor.getFile() instanceof ProfilerVirtualFile) {
        return true;
      }
    }
    return false;
  }
}
