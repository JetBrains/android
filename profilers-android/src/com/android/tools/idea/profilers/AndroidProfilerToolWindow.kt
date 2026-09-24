/*
 * Copyright (C) 2016 The Android Open Source Project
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
package com.android.tools.idea.profilers

import com.android.ddmlib.IDevice
import com.android.tools.adtui.model.AspectObserver
import com.android.tools.idea.IdeInfo
import com.android.tools.idea.flags.StudioFlags
import com.android.tools.idea.model.StudioAndroidModuleInfo
import com.android.tools.idea.profilers.capture.unified.ProfilerVirtualFile
import com.android.tools.idea.project.AndroidNotification
import com.android.tools.idea.run.AndroidRunConfiguration
import com.android.tools.idea.run.deployment.DeviceAndSnapshotComboBoxTargetProvider
import com.android.tools.idea.transport.TransportService
import com.android.tools.idea.transport.TransportServiceProxy.Companion.getDeviceManufacturer
import com.android.tools.idea.transport.TransportServiceProxy.Companion.getDeviceModel
import com.android.tools.nativeSymbolizer.ProjectSymbolSource
import com.android.tools.nativeSymbolizer.SymbolFilesLocator
import com.android.tools.nativeSymbolizer.SymbolSource
import com.android.tools.profiler.proto.Common
import com.android.tools.profilers.IdeProfilerComponents
import com.android.tools.profilers.Notification
import com.android.tools.profilers.ProfilerAspect
import com.android.tools.profilers.ProfilerClient
import com.android.tools.profilers.StudioProfilers
import com.android.tools.profilers.cpu.ProfilerInEditorUtils
import com.android.tools.profilers.sessions.SessionAspect
import com.android.tools.profilers.taskbased.common.constants.strings.StringUtils
import com.android.tools.profilers.taskbased.common.icons.TaskIconUtils
import com.android.tools.profilers.taskbased.home.TaskHomeTabModel
import com.android.tools.profilers.taskbased.home.selections.deviceprocesses.ProcessListModel.ToolbarDeviceSelection
import com.android.tools.profilers.tasks.ProfilerTaskTabs
import com.android.tools.profilers.tasks.ProfilerTaskType
import com.android.tools.profilers.tasks.args.TaskArgs
import com.android.tools.profilers.tasks.args.singleartifact.memory.LegacyJavaKotlinAllocationsTaskArgs
import com.android.tools.profilers.tasks.taskhandlers.ProfilerTaskHandler
import com.android.tools.profilers.tasks.taskhandlers.ProfilerTaskHandlerFactory
import com.intellij.execution.RunManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.invokeLater
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorManagerEvent
import com.intellij.openapi.fileEditor.FileEditorManagerListener
import com.intellij.openapi.fileEditor.FileEditorOpenRequest
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.StartupManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.ToolWindow
import com.intellij.ui.content.Content
import java.awt.BorderLayout
import java.io.File
import java.util.function.Supplier
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JPanel
import org.jetbrains.annotations.VisibleForTesting

class AndroidProfilerToolWindow(private val window: ToolWindowWrapper, private val project: Project) : AspectObserver(), Disposable {
  private val ideProfilerServices: IntellijProfilerServices
  private val ideProfilerComponents: IdeProfilerComponents
  val profilers: StudioProfilers
  private var currentTaskHandler: ProfilerTaskHandler? = null
  private val taskHandlers = HashMap<ProfilerTaskType, ProfilerTaskHandler>()
  private var liveTaskVirtualFile: ProfilerVirtualFile? = null
  /**
   * Tracks whether an explicit task tab / editor tab closure initiated session termination. When true, [registerSessionEndListener] resets
   * the session selection upon receiving the [SessionAspect.ONGOING_SESSION_NEWLY_ENDED] event. When false (e.g. user clicked "Stop" in
   * UI), the session selection is preserved so the completed task remains displayed in the tab.
   */
  private var isTaskTabClosing = false

  private lateinit var homeTab: StudioProfilersHomeTab
  private lateinit var homePanel: JPanel
  private lateinit var pastRecordingsTab: StudioProfilersPastRecordingsTab
  private lateinit var pastRecordingsPanel: JPanel
  private lateinit var profilersTab: StudioProfilersTab
  lateinit var profilersPanel: JPanel
    private set

  init {
    val symbolSource: SymbolSource = ProjectSymbolSource(project)
    val symbolLocator = SymbolFilesLocator(symbolSource)
    val mappingSource: R8MappingSource = ProjectR8MappingSource(project)
    val mappingLocator = MappingFilesLocator(mappingSource)
    ideProfilerServices = IntellijProfilerServices(project, symbolLocator, mappingLocator)
    Disposer.register(this, ideProfilerServices)

    // Ensures the transport service is initialized.
    TransportService.getInstance()

    val client = ProfilerClient(TransportService.channelName)
    try {
      profilers =
        StudioProfilers(
          client,
          ideProfilerServices,
          taskHandlers,
          { taskType, args -> ProfilerTaskTabs.create(project, taskType, args) },
          { ProfilerTaskTabs.open(project) },
          { getToolbarDeviceSelections(project) },
          { getPreferredProcessName(project) },
          ::getCurrentTaskHandler,
        )

      val navigator = ideProfilerServices.codeNavigator
      // CPU ABI architecture, when needed by the code navigator, should be retrieved from StudioProfiler selected session.
      navigator.cpuArchSource = Supplier { profilers.sessionsManager.selectedSessionMetaData.processAbi }

      profilers.addDependency(this).onChange(ProfilerAspect.STAGE) { invokeLater { stageChanged() } }

      // Attempt to find the last-run process and start profiling it. This covers the case where the user presses "Run" (without profiling),
      // but then opens the profiling window manually.
      val processInfo = project.getUserData(LAST_RUN_APP_INFO)
      if (processInfo != null) {
        profilers.setPreferredProcess(processInfo.deviceName, processInfo.processName) { p: Common.Process? ->
          processInfo.processFilter.invoke(p!!)
        }
        project.putUserData(LAST_RUN_APP_INFO, null)
      } else if (!IdeInfo.getInstance().isGameTools) {
        StartupManager.getInstance(project).runWhenProjectIsInitialized {
          profilers.preferredProcessName = getPreferredProcessName(project)
        }
      }

      if (IdeInfo.getInstance().isGameTools && ideProfilerServices.featureConfig.isTaskBasedUxEnabled) {
        invokeLater {
          AndroidNotification.getInstance(project)
            .showBalloon(
              "Unsupported feature detected",
              "Standalone Profiler cannot be used in Task-Based UX mode. Please set the profiler.task.based.ux flag in Android Studio to off" +
                " (or reset it to its default value) and restart the profiler.",
              NotificationType.ERROR,
            )
        }
      }

      ideProfilerComponents = IntellijProfilerComponents(project, this, ideProfilerServices.featureTracker)

      // Create and store the task handlers in a map.
      initializeTaskHandlers()

      if (ideProfilerServices.featureConfig.isTaskBasedUxEnabled) {
        // Initialize the two static/un-closable tabs: home and past recordings tabs.
        homeTab = StudioProfilersHomeTab(profilers, ideProfilerComponents)
        homePanel = JPanel(BorderLayout())
        homePanel.removeAll()
        homePanel.add(homeTab.view.panel)
        homePanel.revalidate()
        homePanel.repaint()
        pastRecordingsTab = StudioProfilersPastRecordingsTab(profilers, ideProfilerComponents)
        pastRecordingsPanel = JPanel(BorderLayout())
        pastRecordingsPanel.removeAll()
        pastRecordingsPanel.add(pastRecordingsTab.view.panel)
        pastRecordingsPanel.revalidate()
        pastRecordingsPanel.repaint()
        registerEditorTabFocusListener()
      }
      // The Profiler tab is initialized here with the home tab so that the view bindings will be ready in the case the user imports a file
      // from a fresh/un-opened Profiler tool window state. While entering a stage from an uninitialized Profiler state after importing is
      // not a possible flow in the Task-Based UX, the initialization of the Profiler tab logic is used for both the Sessions-based Profiler
      // tab and the Task-Based UX Profiler tab, so it must be called in a place that accommodates both tabs.
      initializeProfilerTab()

      ideProfilerServices.featureTracker.trackProfilerToolWindowCreated()
    } catch (t: Throwable) {
      client.shutdownChannel()
      throw t
    }
  }

  private fun getToolbarDeviceSelections(project: Project): List<ToolbarDeviceSelection> {
    val devices = DeviceAndSnapshotComboBoxTargetProvider.getInstance().getDeployTarget(project).getAndroidDevices(project)
    try {
      val selections = devices.map {
        ToolbarDeviceSelection(
          it.name,
          it.version.featureLevel,
          it.isRunning,
          it.isDebuggable,
          it.ddmlibDevice?.serialNumber ?: "",
          it.icon,
        )
      }
      return selections
    } catch (e: Exception) {
      return listOf()
    }
  }

  private fun initializeTaskHandlers() {
    taskHandlers.clear()
    taskHandlers.putAll(ProfilerTaskHandlerFactory.createTaskHandlers(profilers.sessionsManager))
  }

  @VisibleForTesting
  fun createNewTab(component: JComponent, tabName: String, isCloseable: Boolean, icon: Icon? = null): Content {
    val contentManager = window.getContentManager()
    val content =
      contentManager.factory.createContent(component, tabName, false).also { content ->
        content.isCloseable = isCloseable
        icon?.let {
          content.icon = it
          content.putUserData(ToolWindow.SHOW_CONTENT_ICON, true)
        }
      }
    contentManager.addContent(content)
    contentManager.setSelectedContent(content)
    return content
  }

  private fun findHomeTab(): Content? {
    val contentManager = window.getContentManager()
    return if (contentManager.contentCount == 0) null else contentManager.getContent(0)
  }

  private fun findPastRecordingsTab(): Content? {
    val contentManager = window.getContentManager()
    return if (contentManager.contentCount <= 1) null else contentManager.getContent(1)
  }

  private fun findTaskTab(): Content? {
    val contentManager = window.getContentManager()
    return when (contentManager.contentCount) {
      0 -> null
      1 -> null
      2 -> null
      3 -> contentManager.getContent(2)
      else -> throw RuntimeException("Profiler window has more than 3 tabs")
    }
  }

  private fun initializeProfilerTab() {
    profilersTab =
      if (ideProfilerServices.featureConfig.isTaskBasedUxEnabled) StudioProfilersTaskTab(profilers, window, ideProfilerComponents, project)
      else StudioProfilersSessionTab(profilers, window, ideProfilerComponents, project)
    Disposer.register(this, profilersTab)

    profilersPanel = JPanel(BorderLayout())
    profilersPanel.removeAll()
    profilersPanel.add(profilersTab.view.component)
    profilersPanel.revalidate()
    profilersPanel.repaint()
  }

  fun openHomeTab() {
    val homeTab = findHomeTab()
    if (homeTab != null) {
      window.getContentManager().setSelectedContent(homeTab)
    } else {
      createNewTab(homePanel, PROFILER_HOME_TAB_NAME, false)
    }
  }

  fun openPastRecordingsTab() {
    val pastRecordingsTab = findPastRecordingsTab()
    if (pastRecordingsTab != null) {
      window.getContentManager().setSelectedContent(pastRecordingsTab)
    } else {
      createNewTab(pastRecordingsPanel, PROFILER_PAST_RECORDINGS_TAB_NAME, false)
    }
  }

  /**
   * Creates and opens a Profiler task tab for a specified task type. If a task tab has been opened beforehand, the existing tab is reused.
   */
  fun createTaskTab(taskType: ProfilerTaskType, taskArgs: TaskArgs) {
    val isLegacyAllocations = taskArgs is LegacyJavaKotlinAllocationsTaskArgs
    val isLiveTaskInEditor =
      ProfilerInEditorUtils.isLiveTaskInEditorEnabled(profilers.ideServices.featureConfig, taskType, isLegacyAllocations)

    isTaskTabClosing = false

    currentTaskHandler?.exit()
    currentTaskHandler = taskHandlers[taskType]
    currentTaskHandler?.let { taskHandler ->
      val currentSessionId = profilers.sessionsManager.selectedSession.sessionId
      val existingFile = liveTaskVirtualFile
      if (existingFile != null && (existingFile.sessionId != currentSessionId || !isLiveTaskInEditor)) {
        invokeLater { FileEditorManager.getInstance(project).closeFile(existingFile) }
        liveTaskVirtualFile = null
      }

      val enterSuccessful = taskHandler.enter(taskArgs)
      if (isLiveTaskInEditor && enterSuccessful) {
        if (existingFile == null || existingFile.sessionId != currentSessionId) {
          val taskTabTitle = StringUtils.getTaskTabTitle(taskType, profilers.ideServices.featureConfig.isProfilerHomeTabV2Enabled)
          liveTaskVirtualFile = ProfilerVirtualFile(currentSessionId, taskType, taskTabTitle)
        }
        liveTaskVirtualFile?.let { virtualFile ->
          invokeLater {
            FileEditorManager.getInstance(project).requestOpenFile(virtualFile, FileEditorOpenRequest.withFocus(true)).thenAccept {
              updateLiveTaskBanner()
            }
          }
        }
      }
    }

    if (!isLiveTaskInEditor) {
      val taskTab = findTaskTab()
      val taskTabTitle = StringUtils.getTaskTabTitle(taskType, profilers.ideServices.featureConfig.isProfilerHomeTabV2Enabled)

      val taskIcon = TaskIconUtils.getTaskIcon(taskType)
      val createdTaskTab =
        if (taskTab != null) {
          taskTab.displayName = taskTabTitle
          taskTab.icon = taskIcon
          window.getContentManager().setSelectedContent(taskTab)
          taskTab
        } else {
          createNewTab(profilersPanel, taskTabTitle, true, taskIcon)
        }

      val sessionIdAtCreation = profilers.sessionsManager.selectedSession.sessionId
      createdTaskTab.setDisposer { onTaskTabClose(sessionIdAtCreation) }
    }

    registerSessionEndListener(isLiveTaskInEditor)
  }

  /** Closes the Profiler task tab for a specified task type. */
  fun closeTaskTab(taskType: ProfilerTaskType) {
    val contentManager = window.getContentManager()
    val taskTabTitle = StringUtils.getTaskTabTitle(taskType, profilers.ideServices.featureConfig.isProfilerHomeTabV2Enabled)
    val taskTab = contentManager.contents.find { it.displayName == taskTabTitle || it.tabName == taskTabTitle }
    taskTab?.let { content -> contentManager.removeContent(content, true) }
  }

  /**
   * Notifies the tool window that an editor tab was closed. [sessionId] is provided so we can safely ignore the closure event if it doesn't
   * belong to the actively running session (e.g. when replacing an old tab with a new one).
   */
  fun notifyEditorTabClosed(sessionId: Long) {
    onTaskTabClose(sessionId)
    updateLiveTaskBanner()
  }

  private fun onTaskTabClose(sessionId: Long) {
    val sessionsManager = profilers.sessionsManager

    if (sessionsManager.selectedSession.sessionId != sessionId) {
      return
    }

    if (profilers.isStopped) {
      sessionsManager.removeDependencies(this)
      currentTaskHandler?.exit()
      currentTaskHandler = null
      return
    }

    if (liveTaskVirtualFile?.sessionId == sessionId) {
      liveTaskVirtualFile = null
    }

    // On close of the task tab, end the current session/task if its ongoing
    // Once the session end event is received, reset the selected session
    // to reflect that the closed task is no longer selected
    if (sessionsManager.isSessionAlive) {
      isTaskTabClosing = true
      currentTaskHandler?.takeIf { it.canStop() }?.stopTask()
    } else {
      isTaskTabClosing = false
      // Perform session cleanup and deregister listener.
      sessionsManager.removeDependencies(this)
      sessionsManager.resetSessionSelection()
    }

    currentTaskHandler?.exit()
    currentTaskHandler = null
  }

  private fun registerSessionEndListener(isLiveTaskInEditor: Boolean) {
    val sessionsManager = profilers.sessionsManager

    sessionsManager.removeDependencies(this)
    sessionsManager.addDependency(this).onChange(SessionAspect.ONGOING_SESSION_NEWLY_ENDED) {
      invokeLater {
        // In an edge-case scenario if another session is started we do not want to clean up the new session.
        // This check prevents the session cleanup logic to be fired if a new session has started.
        if (sessionsManager.isSessionAlive) return@invokeLater

        if (isLiveTaskInEditor) {
          // Keep [liveTaskVirtualFile] after the session ends: the editor tab still shows the completed task, and the next
          // [createTaskTab] relies on this reference to close it before the shared profilers panel is moved to a new tab.
          updateLiveTaskBanner()
        }

        currentTaskHandler?.takeIf { it.canStop() }?.stopTask()

        // If the task tab is closed, reset the selected session.
        // Also see [onTaskTabClose].
        if (isTaskTabClosing || (findTaskTab() == null && !isLiveTaskInEditor)) {
          isTaskTabClosing = false
          sessionsManager.removeDependencies(this)
          sessionsManager.resetSessionSelection()
        }
      }
    }
  }

  /**
   * Opens an existing Profiler task tab. There is at most one existing task tab at any time that can be opened. Returns true if the task
   * tab was opened inside the tool window, false if opened in the editor.
   */
  fun openTaskTab(): Boolean {
    val taskTab = findTaskTab()
    if (taskTab != null) {
      window.getContentManager().setSelectedContent(taskTab)
      return true
    } else {
      liveTaskVirtualFile?.let { virtualFile ->
        val fileEditorManager = FileEditorManager.getInstance(project)
        if (fileEditorManager.isFileOpen(virtualFile)) {
          invokeLater {
            fileEditorManager.requestOpenFile(virtualFile, FileEditorOpenRequest.withFocus(true)).thenAccept {
              updateLiveTaskBanner()
            }
          }
        }
      }
      return false
    }
  }

  /** Sets the profiler's auto-profiling process in case it has been unset. */
  fun profile(processInfo: PreferredProcessInfo) {
    profilers.setPreferredProcess(processInfo.deviceName, processInfo.processName) { p: Common.Process? ->
      processInfo.processFilter.invoke(p!!)
    }
  }

  /** Disables auto device+process selection. See: [StudioProfilers.setAutoProfilingEnabled] */
  fun disableAutoProfiling() {
    profilers.autoProfilingEnabled = false
  }

  /** Tries to import a file into an imported session of the profilers and shows an error balloon if it fails to do so. */
  fun openFile(file: VirtualFile) {
    if (!profilers.sessionsManager.importSessionFromFile(File(file.path))) {
      ideProfilerServices.showNotification(OPEN_FILE_FAILURE_NOTIFICATION)
    }
  }

  override fun dispose() {
    profilers.stop()
  }

  private fun stageChanged() {
    if (profilers.isStopped) {
      window.removeContent()
    }
  }

  private fun getCurrentTaskHandler(): ProfilerTaskHandler? {
    return currentTaskHandler
  }

  /**
   * Registers a listener on [FileEditorManagerListener.FILE_EDITOR_MANAGER] to detect when profiler editor tabs are opened, closed, or
   * switch selection/focus state.
   */
  private fun registerEditorTabFocusListener() {
    project.messageBus
      .connect(this)
      .subscribe(
        FileEditorManagerListener.FILE_EDITOR_MANAGER,
        object : FileEditorManagerListener {
          override fun selectionChanged(event: FileEditorManagerEvent) {
            updateLiveTaskBanner()
          }

          override fun fileOpened(source: FileEditorManager, file: VirtualFile) {
            if (file is ProfilerVirtualFile) {
              updateLiveTaskBanner()
            }
          }

          override fun fileClosed(source: FileEditorManager, file: VirtualFile) {
            if (file is ProfilerVirtualFile) {
              updateLiveTaskBanner()
            }
          }
        },
      )
    updateLiveTaskBanner()
  }

  /**
   * Updates [TaskHomeTabModel.unfocusedLiveTaskInEditor] based on the current editor selection state. If a live profiler task tab is
   * currently open but not focused/selected, informs the Home tab model so it can display the banner.
   */
  private fun updateLiveTaskBanner() {
    if (project.isDisposed) return
    val fileEditorManager = FileEditorManager.getInstance(project)
    val openLiveFile = liveTaskVirtualFile?.takeIf {
      fileEditorManager.isFileOpen(it) &&
        it.sessionId == profilers.sessionsManager.selectedSession.sessionId &&
        profilers.sessionsManager.isSessionAlive
    }

    if (openLiveFile == null) {
      profilers.taskHomeTabModel.setUnfocusedLiveTaskInEditor(null)
      return
    }

    val isSelected = fileEditorManager.selectedFiles.contains(openLiveFile)
    if (isSelected) {
      profilers.taskHomeTabModel.setUnfocusedLiveTaskInEditor(null)
    } else {
      profilers.taskHomeTabModel.setUnfocusedLiveTaskInEditor(openLiveFile.taskType)
    }
  }

  companion object {

    private const val PROFILER_HOME_TAB_NAME = "Home"
    private const val PROFILER_PAST_RECORDINGS_TAB_NAME = "Past Recordings"

    /**
     * Key for storing the last app that was run when the profiler window was not opened. This allows the Profilers to start auto-profiling
     * that app when the user opens the window at a later time.
     */
    @JvmField val LAST_RUN_APP_INFO = Key.create<PreferredProcessInfo>("Profiler.Last.Run.App")
    private val OPEN_FILE_FAILURE_NOTIFICATION =
      Notification(
        Notification.Severity.ERROR,
        "Failed to open file",
        "The profiler was unable to open the selected file. Please try opening it " + "again or select a different file.",
        null,
      )

    /**
     * Analogous to [StudioProfilers.buildDeviceName] but works with an [IDevice] instead.
     *
     * @return A string of the format: {Manufacturer Model}.
     */
    @JvmStatic
    fun getDeviceDisplayName(device: IDevice): String {
      val manufacturer = getDeviceManufacturer(device)
      val model = getDeviceModel(device)
      val serial = device.serialNumber
      return getDeviceDisplayName(manufacturer, model, serial)
    }

    /** Gets the display name of a device with the given manufacturer, model, and serial string. */
    fun getDeviceDisplayName(manufacturer: String, model: String, serial: String): String {
      var deviceModel = model
      val deviceNameBuilder = StringBuilder()
      val suffix = String.format("-%s", serial)
      if (deviceModel.endsWith(suffix)) {
        deviceModel = deviceModel.substring(0, deviceModel.length - suffix.length)
      }
      if (!StringUtil.isEmpty(manufacturer) && !deviceModel.uppercase().startsWith(manufacturer.uppercase())) {
        deviceNameBuilder.append(manufacturer)
        deviceNameBuilder.append(" ")
      }
      deviceNameBuilder.append(deviceModel)

      return deviceNameBuilder.toString()
    }

    private fun getPreferredProcessName(project: Project): String? {
      if (StudioFlags.PROFILER_TASK_BASED_UX.get()) {
        // There can only be up to one Android app module per selected configuration as the call to getModules can only return up to one
        // module per AndroidRunConfiguration.
        return (RunManager.getInstance(project).selectedConfiguration?.configuration as? AndroidRunConfiguration)
          ?.modules
          ?.map { StudioAndroidModuleInfo.getInstance(it) }
          ?.map { it?.packageName }
          ?.firstOrNull()
      } else {
        for (module in ModuleManager.getInstance(project).modules) {
          val moduleName = getModuleName(module)
          if (moduleName != null) {
            return moduleName
          }
        }
        return null
      }
    }

    private fun getModuleName(module: Module): String? {
      val moduleInfo = StudioAndroidModuleInfo.getInstance(module)
      if (moduleInfo != null) {
        val pkg = moduleInfo.packageName
        if (pkg != null) {
          return pkg
        }
      }
      return null
    }
  }
}
