/*
 * Copyright (C) 2025 The Android Open Source Project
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
package com.android.tools.idea.avd

import com.android.adblib.ConnectedDevice
import com.android.adblib.tools.aiglasses.AiGlassesPairing
import com.android.adblib.tools.aiglasses.ShellCommandException
import com.android.sdklib.deviceprovisioner.ActivationAction
import com.android.sdklib.deviceprovisioner.AvdDeviceError
import com.android.sdklib.deviceprovisioner.AvdScanner
import com.android.sdklib.deviceprovisioner.BootSnapshotAction
import com.android.sdklib.deviceprovisioner.ColdBootAction
import com.android.sdklib.deviceprovisioner.CreateDeviceAction
import com.android.sdklib.deviceprovisioner.DeactivationAction
import com.android.sdklib.deviceprovisioner.DeviceAction
import com.android.sdklib.deviceprovisioner.DeviceActionException
import com.android.sdklib.deviceprovisioner.DeviceError
import com.android.sdklib.deviceprovisioner.DeviceHandle
import com.android.sdklib.deviceprovisioner.DeviceId
import com.android.sdklib.deviceprovisioner.DeviceProvisionerPlugin
import com.android.sdklib.deviceprovisioner.DeviceState
import com.android.sdklib.deviceprovisioner.DeviceState.Connected
import com.android.sdklib.deviceprovisioner.DeviceState.Disconnected
import com.android.sdklib.deviceprovisioner.DeviceType
import com.android.sdklib.deviceprovisioner.Extension
import com.android.sdklib.deviceprovisioner.GlassesPairableDeviceHandle
import com.android.sdklib.deviceprovisioner.LocalEmulatorContext
import com.android.sdklib.deviceprovisioner.LocalEmulatorDeviceHandle
import com.android.sdklib.deviceprovisioner.LocalEmulatorProperties
import com.android.sdklib.deviceprovisioner.LocalEmulatorProvisionerPlugin
import com.android.sdklib.deviceprovisioner.LocalEmulatorSnapshot
import com.android.sdklib.deviceprovisioner.LocalEmulatorSnapshotReader
import com.android.sdklib.deviceprovisioner.RepairDeviceAction
import com.android.sdklib.deviceprovisioner.Snapshot
import com.android.sdklib.deviceprovisioner.WipeDataAction
import com.android.sdklib.deviceprovisioner.awaitReady
import com.android.sdklib.internal.avd.AvdInfo
import com.android.sdklib.internal.avd.AvdInfo.AvdStatus
import com.android.sdklib.internal.avd.BootMode
import com.android.sdklib.internal.avd.BootSnapshot
import com.android.sdklib.internal.avd.ColdBoot
import com.android.tools.idea.avd.EditVirtualDeviceDialog.Mode
import com.android.tools.idea.avd.glassespairing.GlassesPairingLockService
import com.android.tools.idea.avd.glassespairing.GlassesPairingResult
import com.android.tools.idea.avd.glassespairing.GlassesPairingUsageTracker
import com.android.tools.idea.avd.glassespairing.GlassesPairingWizard
import com.android.tools.idea.avd.glassespairing.userInvolvementRequired
import com.android.tools.idea.avdmanager.AccelerationErrorCode
import com.android.tools.idea.avdmanager.AccelerationErrorSolution
import com.android.tools.idea.avdmanager.AvdManagerConnection
import com.android.tools.idea.avdmanager.RunningAvdTracker
import com.android.tools.idea.avdmanager.checkAcceleration
import com.android.tools.idea.avdmanager.logHypervisorMigrationEvent
import com.android.tools.idea.deviceprovisioner.DeletableDeviceHandle
import com.android.tools.idea.deviceprovisioner.DuplicatableDeviceHandle
import com.android.tools.idea.deviceprovisioner.EditableDeviceHandle
import com.android.tools.idea.deviceprovisioner.GlassesInteractivePairableDeviceHandle
import com.android.tools.idea.deviceprovisioner.NotificationBannersExtension
import com.android.tools.idea.deviceprovisioner.ShowableOnDiskDeviceHandle
import com.android.tools.idea.deviceprovisioner.StudioDefaultDeviceActionPresentation
import com.android.tools.idea.sdk.AndroidSdks
import com.android.tools.idea.sdk.wizard.SdkQuickfixUtils
import com.google.wireless.android.sdk.stats.EmulatorWindowsHypervisorMigrationEvent
import com.google.wireless.android.sdk.stats.GlassesPairingEvent
import com.intellij.icons.AllIcons
import com.intellij.ide.actions.RevealFileAction
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DoNotAskOption
import com.intellij.openapi.ui.MessageDialogBuilder
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.wm.WindowManager
import com.intellij.ui.EditorNotificationPanel
import icons.StudioIcons
import java.awt.Component
import java.io.IOException
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class StudioLocalEmulatorProvisionerPlugin(
  val scope: CoroutineScope,
  val basePlugin: LocalEmulatorProvisionerPlugin,
  val context: LocalEmulatorContext,
  val project: Project?,
  val avdScanner: AvdScanner,
  val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : DeviceProvisionerPlugin by basePlugin {
  private val accelerationError = MutableStateFlow(AccelerationErrorCode.ALREADY_INSTALLED)

  override fun <T : Extension> extension(extensionClass: Class<T>): T? {
    return if (extensionClass == NotificationBannersExtension::class.java) {
      @Suppress("UNCHECKED_CAST") NotificationBannersExtension(notificationBanners) as T
    } else {
      basePlugin.extension(extensionClass)
    }
  }

  suspend fun refreshDevices() {
    avdScanner.rescan()
  }

  private val _devices = MutableStateFlow<List<StudioLocalEmulatorDeviceHandle>>(emptyList())
  override val devices: StateFlow<List<StudioLocalEmulatorDeviceHandle>> = _devices.asStateFlow()

  init {
    scope.launch {
      val handles = mutableMapOf<LocalEmulatorDeviceHandle, StudioLocalEmulatorDeviceHandle>()
      basePlugin.devices.collect { baseHandles ->
        val wrappedHandles = mutableListOf<StudioLocalEmulatorDeviceHandle>()
        for (baseHandle in baseHandles) {
          wrappedHandles.add(
            handles.computeIfAbsent(baseHandle as LocalEmulatorDeviceHandle) {
              StudioLocalEmulatorDeviceHandle(project, baseHandle, context, devices, ioDispatcher)
            }
          )
        }
        handles.keys.retainAll(baseHandles.toSet())
        _devices.value = wrappedHandles.toList()
      }
    }
  }

  private val notificationBanners: StateFlow<List<EditorNotificationPanel>> =
    combine(devices, accelerationError, dismissedErrors) { deviceList, accelError, dismissed ->
        if (deviceList.isEmpty() || accelError == AccelerationErrorCode.ALREADY_INSTALLED || dismissed.contains(accelError)) emptyList()
        else listOf(EmulatorCheckResultBanner(accelError))
      }
      .stateIn(scope, SharingStarted.Eagerly, emptyList())

  override val createDeviceAction =
    object : CreateDeviceAction {
      override val presentation =
        MutableStateFlow(StudioDefaultDeviceActionPresentation.fromContext().copy(label = "Create Virtual Device")).asStateFlow()

      override suspend fun create(parent: Component?) {
        if (showAddDeviceDialog(project, parent) != null) {
          refreshDevices()
        }
      }
    }

  init {
    refreshAccelerationCheck()
  }

  private fun refreshAccelerationCheck() {
    scope.launch(Dispatchers.Default) { accelerationError.value = checkAcceleration(AndroidSdks.getInstance().tryToChooseSdkHandler()) }
  }

  private inner class EmulatorCheckResultBanner(accelError: AccelerationErrorCode) :
    EditorNotificationPanel(if (accelError.isInfo()) Status.Info else Status.Error) {
    init {
      text = "<html>" + accelError.problem + "</html>"
      icon(if (accelError.isInfo()) StudioIcons.Common.INFO else StudioIcons.Common.ERROR)
      createActionLabel(accelError.solution.description) {
        AccelerationErrorSolution.getActionForFix(accelError, project, { refreshAccelerationCheck() }, null).run()
      }
      if (accelError == AccelerationErrorCode.WHPX_RECOMMENDED) {
        logHypervisorMigrationEvent(EmulatorWindowsHypervisorMigrationEvent.Action.BANNER_SHOW)
      }
      if (accelError.isInfo()) {
        setCloseAction {
          isVisible = false
          dismissedErrors.update { it + accelError }
        }
      }
    }
  }

  companion object {
    private val dismissedErrors = MutableStateFlow<Set<AccelerationErrorCode>>(emptySet())
  }
}

class StudioLocalEmulatorDeviceHandle(
  private val project: Project?,
  private val baseDeviceHandle: LocalEmulatorDeviceHandle,
  private val context: LocalEmulatorContext,
  private val deviceHandleFlow: StateFlow<List<StudioLocalEmulatorDeviceHandle>>,
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
  private val edtDispatcher: CoroutineContext = Dispatchers.EDT,
) :
  GlassesPairableDeviceHandle by baseDeviceHandle,
  GlassesInteractivePairableDeviceHandle,
  EditableDeviceHandle,
  DuplicatableDeviceHandle,
  ShowableOnDiskDeviceHandle,
  DeletableDeviceHandle {
  fun updatePairedPhone(phone: StudioLocalEmulatorDeviceHandle?) = baseDeviceHandle.updatePairedPhone(phone?.baseDeviceHandle)

  // Do not cache this; getDefaultAvdManagerConnection() changes when the local SDK path changes.
  private val avdManagerConnection
    get() = AvdManagerConnection.getDefaultAvdManagerConnection()

  private val runningAvdTracker
    get() = RunningAvdTracker.getInstance()

  private val logger: Logger
    get() = thisLogger()

  private val adbLogger
    get() = context.logger

  private val avdInfo by baseDeviceHandle::avdInfo
  private val onDiskAvdInfo by baseDeviceHandle::onDiskAvdInfo

  private suspend fun refreshDevices() {
    baseDeviceHandle.avdScanner.rescan()
  }

  // Returning GlassesPairingResult instead of just the device handle allows
  // propagating the MAC address back to avoid race conditions.
  internal var wizardProvider:
    suspend (Component?, Project?, Flow<List<DeviceHandle>>, DeviceHandle?, DeviceHandle?) -> GlassesPairingResult? =
    GlassesPairingWizard::show

  internal fun refreshDevicesAsync() {
    baseDeviceHandle.avdScanner.rescanAsync()
  }

  private val defaultPresentation: DeviceAction.DefaultPresentation = StudioDefaultDeviceActionPresentation

  private suspend fun doActivate(action: suspend () -> Unit) {
    // If we have a companion phone, launch it in parallel when we launch.
    val companionHandle = state.properties.pairedPhoneId?.let { phoneId -> deviceHandleFlow.value.find { it.id == phoneId } }
    if (companionHandle != null && companionHandle.activationAction.presentation.value.enabled) {
      coroutineScope {
        launch { baseDeviceHandle.activate(action) }
        launch { companionHandle.activationAction.activate() }
      }
    } else {
      baseDeviceHandle.activate(action)
    }

    if (state.properties.deviceType == DeviceType.AI_GLASSES && state.properties.pairedPhoneId == null) {
      scope.launch {
        val state = withTimeoutOrNull(2.minutes) { awaitReady() } ?: return@launch
        if (state.connectedDevice.isUnpaired()) {
          launchAutomaticGlassesPairing()
        }
      }
    }
  }

  private suspend fun ConnectedDevice.isUnpaired(): Boolean =
    with(AiGlassesPairing(session)) {
      try {
        getPairedBluetoothDeviceCount() == 0
      } catch (e: CancellationException) {
        throw e
      } catch (e: Exception) {
        logger.warn("Failed to get paired Bluetooth device count", e)
        false
      }
    }

  private suspend fun startAvd(avdInfo: AvdInfo, bootMode: BootMode): Unit =
    // Note: the original DeviceManager does this in UI thread, but this may call
    // @Slow methods so switch
    withContext(Dispatchers.Default) { avdManagerConnection.startAvd(project, avdInfo, bootMode = bootMode) }

  override val activationAction =
    object : ActivationAction {
      override val presentation = defaultPresentation.fromContext().enabledIfActivatable()

      override suspend fun activate() {
        doActivate {
          // Consult the config to see what the default boot method is.
          val bootMode = BootMode.fromProperties(avdInfo.properties)
          startAvd(avdInfo, bootMode)
        }
      }
    }

  override val coldBootAction =
    object : ColdBootAction {
      override val presentation = defaultPresentation.fromContext().enabledIfActivatable()

      override suspend fun activate() {
        doActivate { startAvd(avdInfo, ColdBoot) }
      }
    }

  override val bootSnapshotAction = LocalEmulatorBootSnapshotAction()

  inner class LocalEmulatorBootSnapshotAction : BootSnapshotAction {

    override val presentation = defaultPresentation.fromContext().enabledIfActivatable()

    override suspend fun snapshots(): List<LocalEmulatorSnapshot> =
      withContext(ioDispatcher) { LocalEmulatorSnapshotReader(adbLogger).readSnapshots(avdInfo.dataFolderPath.resolve("snapshots")) }

    override suspend fun activate(snapshot: Snapshot) {
      doActivate {
        val snapshotName = (snapshot as LocalEmulatorSnapshot).path.fileName.toString()
        startAvd(avdInfo, BootSnapshot(snapshotName))
      }
    }
  }

  override val deactivationAction: DeactivationAction =
    object : DeactivationAction {
      // We could check this with AvdManagerConnection.isAvdRunning, but that's expensive, and if
      // it's not running we should see it from ADB anyway
      override val presentation = defaultPresentation.fromContext().enabledIf { it is Connected && !it.isTransitioning }

      /** Attempts to stop the AVD. We can either use the emulator console or AvdManager (which uses a shell command to kill the process) */
      override suspend fun deactivate() {
        baseDeviceHandle.deactivate {
          baseDeviceHandle.emulatorConsole?.let {
            try {
              it.kill()
              runningAvdTracker.shuttingDown(avdInfo.dataFolderPath)
              return@deactivate
            } catch (e: IOException) {
              // Connection to emulator console is closed, possibly due to a harmless race condition.
              logger.debug("Failed to shutdown via emulator console; falling back to AvdManager", e)
            }
          }
          withContext(Dispatchers.Default) { avdManagerConnection.stopAvd(avdInfo) }
        }
      }
    }

  override fun edit(project: Project?, parent: Component?) {
    if (EditVirtualDeviceDialog.show(project, parent, onDiskAvdInfo, Mode.EDIT)) {
      refreshDevicesAsync()
    }
  }

  override val repairDeviceAction =
    object : RepairDeviceAction {
      override val presentation =
        DeviceAction.Presentation(label = "Download system image", icon = AllIcons.Actions.Download, enabled = false).enabledIf {
          (it.error as? AvdDeviceError)?.status == AvdStatus.ERROR_IMAGE_MISSING
        }

      override suspend fun repair() {
        val path = AvdManagerConnection.getRequiredSystemImagePath(avdInfo) ?: return
        withContext(edtDispatcher) { SdkQuickfixUtils.createDialogForPaths(project, listOf(path))?.showAndGet() }
        refreshDevices()
      }
    }

  override fun show() {
    RevealFileAction.openDirectory(avdInfo.dataFolderPath)
  }

  override fun isDuplicateEnabled(): Boolean = state.isStopped()

  override fun duplicate(project: Project?, parent: Component?) {
    if (!isDuplicateEnabled()) return
    EditVirtualDeviceDialog.show(project, parent, onDiskAvdInfo, Mode.DUPLICATE)
    refreshDevicesAsync()
  }

  override val wipeDataAction: WipeDataAction =
    object : WipeDataAction {
      override val presentation = defaultPresentation.fromContext().enabledIfStopped()

      override suspend fun wipeData() {
        withContext(ioDispatcher) {
          val properties = state.properties
          val hasCompanions = properties.pairedPhoneId != null || properties.pairedGlassesInfos.isNotEmpty()
          if (avdManagerConnection.wipeUserData(avdInfo)) {
            if (hasCompanions) {
              GlassesPairingUsageTracker.log(GlassesPairingEvent.EventKind.CASCADING_WIPE_INITIATED)
            }
            // Clean up companions before clearing local state
            unpairFromCompanions()

            updatePairedPhone(null)
            clearPairedGlasses()
          } else {
            withContext(edtDispatcher) {
              Messages.showErrorDialog(
                project,
                "Failed to wipe data. Please check that the emulator and its files are not in use and try again.",
                "Wipe Data Error",
              )
            }
          }
        }
      }
    }

  override fun isDeleteEnabled() = state.isStopped()

  override suspend fun delete(project: Project?) {
    withContext(ioDispatcher) {
      val properties = state.properties
      val hasCompanions = properties.pairedPhoneId != null || properties.pairedGlassesInfos.isNotEmpty()
      if (avdManagerConnection.deleteAvd(avdInfo)) {
        if (hasCompanions) {
          GlassesPairingUsageTracker.log(GlassesPairingEvent.EventKind.CASCADING_WIPE_INITIATED)
        }
        unpairFromCompanions()
      } else {
        withContext(edtDispatcher) {
          if (
            MessageDialogBuilder.okCancel(
                "Could Not Delete All AVD Files",
                "There may be additional files remaining in the AVD directory. To fully delete " +
                  "the AVD, open the directory and manually delete the files.",
              )
              .yesText("Open Directory")
              .noText("OK")
              .icon(Messages.getInformationIcon())
              .ask(project)
          ) {
            show()
          }
        }
      }
      refreshDevices()
    }
  }

  private suspend fun unpairFromCompanions(): Boolean {
    val properties = state.properties
    logger.info("Unpairing companions for device $id")
    try {
      val phoneId = properties.pairedPhoneId
      if (phoneId != null) {
        val phoneHandle = deviceHandleFlow.value.find { it.id == phoneId }
        phoneHandle?.removePairedGlasses(id)
      } else {
        // Unpair from all paired glasses. For glasses devices, pairedGlassesInfos is empty,
        // so this is a no-op.
        properties.pairedGlassesInfos.forEach { glassesInfo ->
          val glassesHandle = deviceHandleFlow.value.find { it.id == glassesInfo.id }
          glassesHandle?.updatePairedPhone(null)
        }
      }
      return true
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      logger.warn("Failed to unpair companions from $id", e)
      return false
    }
  }

  private val aiGlassesAutoPairingDisabledPropertyKey
    get() = "ai.glasses.auto.pairing.disabled.$id"

  suspend fun launchAutomaticGlassesPairing() {
    if (PropertiesComponent.getInstance().isTrueValue(aiGlassesAutoPairingDisabledPropertyKey)) return
    val lockService = service<GlassesPairingLockService>()
    if (lockService.isWizardOpen.value) return

    withContext(edtDispatcher) {
      if (lockService.isWizardOpen.value) return@withContext
      val parent = WindowManager.getInstance().suggestParentWindow(project)
      while (!pairGlasses(parent, project)) {
        if (confirmPairingWizardCancellation()) break
      }
    }
  }

  private fun confirmPairingWizardCancellation(): Boolean =
    MessageDialogBuilder.okCancel(
        "Quit Glasses emulator pairing assistant",
        "Stop pairing assistant?\n\nYou can launch the pairing assistant again from the glasses emulator's overflow menu in Device Manager.",
      )
      .yesText("Quit Pairing Assistant")
      .doNotAsk(
        object : DoNotAskOption.Adapter() {
          override fun getDoNotShowMessage() = "Do not auto-launch pairing assistant again for this device"

          override fun isSelectedByDefault() = false

          override fun rememberChoice(isSelected: Boolean, exitCode: Int) {
            PropertiesComponent.getInstance().setValue(aiGlassesAutoPairingDisabledPropertyKey, isSelected)
          }
        }
      )
      .ask(project)

  override fun isPairGlassesEnabled(): Boolean =
    !service<GlassesPairingLockService>().isWizardOpen.value &&
      when (val properties = state.properties) {
        is LocalEmulatorProperties ->
          properties.deviceType == DeviceType.AI_GLASSES ||
            (properties.deviceType == DeviceType.HANDHELD && properties.isAiGlassesCompatible)
        else -> false
      }

  override suspend fun pairGlasses(parent: Component?, project: Project?): Boolean {
    val isGlasses = state.properties.deviceType == DeviceType.AI_GLASSES
    val glassesParam = if (isGlasses) this else null
    val phoneParam = if (isGlasses) null else this
    logger.info("User initiated Glasses Pairing Wizard for $id")
    val result = withContext(edtDispatcher) { wizardProvider(parent, project, deviceHandleFlow, glassesParam, phoneParam) }

    if (result != null) {
      val pairedPhone = result.phone as? StudioLocalEmulatorDeviceHandle
      val pairedGlasses = result.glasses as? StudioLocalEmulatorDeviceHandle
      val mac = result.glassesMacAddress
      if (pairedPhone != null && pairedGlasses != null) {
        try {
          withContext(ioDispatcher) {
            pairedPhone.addPairedGlasses(pairedGlasses.id, mac)
            pairedGlasses.updatePairedPhone(pairedPhone)
            refreshDevices()
            logger.info("Successfully paired glasses ${pairedGlasses.id} with phone ${pairedPhone.id}")
          }
          // Wait for the pairing status to update, then show the devices side by side.
          scope.launch {
            withTimeoutOrNull(5.seconds) {
              pairedPhone.stateFlow.first { state -> state.properties.pairedGlassesInfos.any { it.id == pairedGlasses.id } }
              pairedGlasses.stateFlow.first { it.properties.pairedPhoneId == pairedPhone.id }
            }
            withContext(edtDispatcher) {
              if (project?.isDisposed == false) {
                project.userInvolvementRequired(pairedGlasses, pairedPhone)
              }
            }
          }
        } catch (e: IOException) {
          logger.warn("Failed to write pairing config", e)
          withContext(edtDispatcher) {
            Messages.showErrorDialog(
              project,
              "Failed to save pairing configuration. Please check disk space and permissions.",
              "Pairing Error",
            )
          }
          return true
        }
      }
      return true
    }
    return false
  }

  override fun isUnpairGlassesEnabled(): Boolean =
    state.properties.deviceType == DeviceType.AI_GLASSES && state.properties.pairedPhoneId != null && !state.isTransitioning

  override suspend fun unpairGlasses(parent: Component?) {
    GlassesPairingUsageTracker.log(GlassesPairingEvent.EventKind.UNPAIR_ACTION_CLICKED)
    val properties = state.properties
    val phoneId = properties.pairedPhoneId
    val glassesId = this.id

    val phoneHandle = phoneId?.let { id -> deviceHandleFlow.value.find { it.id == id } }
    // Multi-tier MAC resolution: if the phone's host .ini lacks the glasses MAC, query the
    // live glasses AVD directly via getBluetoothAddress() so the IDE can construct and dispatch
    // the targeted UNPAIR broadcast intent to the companion app running on the phone.
    val glassesMac =
      phoneHandle?.state?.properties?.pairedGlassesInfos?.find { it.id == glassesId }?.mac
        ?: state.connectedDevice?.let { dev -> with(AiGlassesPairing(dev.session)) { dev.getBluetoothAddress() } }
    if (phoneHandle != null && glassesMac != null) {
      val phoneDevice = phoneHandle.state.connectedDevice
      if (phoneDevice != null) {
        try {
          val adbSession = phoneDevice.session
          val pairing = AiGlassesPairing(adbSession)
          withContext(ioDispatcher) { with(pairing) { phoneDevice.sendUnpairCommand(glassesMac) } }
        } catch (e: CancellationException) {
          throw e
        } catch (e: ShellCommandException) {
          logger.warn("Failed to send unpair command to companion phone ${phoneHandle.state.properties.title}", e)
        } catch (e: IOException) {
          logger.warn("Network I/O failure sending unpair command to companion phone ${phoneHandle.state.properties.title}", e)
        }
      }
    }

    // 2. If Glasses (Self) is running or transitioning, deactivate it and wait for it to fully stop
    if (!state.isStopped()) {
      val stopped =
        try {
          deactivationAction.deactivate()
          withTimeoutOrNull(30.seconds) { stateFlow.first { it.isStopped() } } != null
        } catch (e: CancellationException) {
          throw e
        } catch (e: DeviceActionException) {
          logger.warn("Failed to deactivate glasses AVD ${properties.title}", e)
          false
        }
      if (!stopped) {
        GlassesPairingUsageTracker.log(GlassesPairingEvent.EventKind.UNPAIR_FAILED)
        withContext(edtDispatcher) {
          Messages.showErrorDialog(project, "Failed to stop ${properties.title} emulator process.", "Unpair Error")
        }
        return
      }
    }

    // 3. Wipe Glasses (Self) userdata directly via avdManagerConnection
    val wipeSuccess =
      withContext(ioDispatcher) {
        try {
          avdManagerConnection.wipeUserData(avdInfo)
        } catch (e: CancellationException) {
          throw e
        } catch (e: DeviceActionException) {
          logger.warn("Action error wiping glasses AVD userdata ${properties.title}", e)
          false
        } catch (e: IOException) {
          logger.warn("I/O failure wiping glasses AVD userdata ${properties.title}", e)
          false
        }
      }
    if (!wipeSuccess) {
      GlassesPairingUsageTracker.log(GlassesPairingEvent.EventKind.UNPAIR_FAILED)
      withContext(edtDispatcher) { Messages.showErrorDialog(project, "Failed to wipe data on ${properties.title}.", "Unpair Error") }
      return
    }

    // 4. Clear persistent settings on host symmetrically
    val success =
      withContext(ioDispatcher) {
        val ok = unpairFromCompanions()
        updatePairedPhone(null)
        ok
      }
    if (success) {
      GlassesPairingUsageTracker.log(GlassesPairingEvent.EventKind.UNPAIR_SUCCESSFUL)
    } else {
      GlassesPairingUsageTracker.log(GlassesPairingEvent.EventKind.UNPAIR_FAILED)
      withContext(edtDispatcher) {
        val phoneTitle = phoneHandle?.state?.properties?.title ?: "companion phone"
        Messages.showErrorDialog(project, "Failed to clear pairing configuration on $phoneTitle.", "Unpair Error")
      }
    }
  }

  private fun DeviceAction.Presentation.enabledIf(condition: (DeviceState) -> Boolean) =
    stateFlow.map { this.copy(enabled = condition(it)) }.stateIn(scope, SharingStarted.Eagerly, this)

  private fun DeviceState.isStopped() = this is Disconnected && !this.isTransitioning

  private fun DeviceAction.Presentation.enabledIfStopped() = enabledIf { it.isStopped() }

  private fun DeviceAction.Presentation.enabledIfActivatable() = enabledIf {
    it.isStopped() && it.error?.severity != DeviceError.Severity.ERROR
  }
}
