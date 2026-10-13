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
package com.android.tools.idea.avd.glassespairing

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.android.adblib.ConnectedDevice
import com.android.adblib.testingutils.CoroutineTestUtils.yieldUntil
import com.android.flags.junit.FlagRule
import com.android.sdklib.AndroidTargetHash
import com.android.sdklib.AndroidVersion
import com.android.sdklib.deviceprovisioner.AbstractAvdScanner
import com.android.sdklib.deviceprovisioner.ActivationAction
import com.android.sdklib.deviceprovisioner.DeviceHandle
import com.android.sdklib.deviceprovisioner.DeviceId
import com.android.sdklib.deviceprovisioner.DeviceProperties
import com.android.sdklib.deviceprovisioner.DeviceState
import com.android.sdklib.deviceprovisioner.DeviceType
import com.android.sdklib.deviceprovisioner.EmptyIcon
import com.android.sdklib.deviceprovisioner.LocalEmulatorProperties
import com.android.sdklib.deviceprovisioner.testing.FakeDeviceProvisionerPlugin
import com.android.sdklib.internal.avd.AvdInfo
import com.android.sdklib.internal.avd.ConfigKey
import com.android.tools.adtui.compose.TestComposeWizard
import com.android.tools.adtui.compose.utils.StudioComposeTestRule.Companion.createStudioComposeTestRule
import com.android.tools.analytics.UsageTracker
import com.android.tools.analytics.UsageTrackerWriter
import com.android.tools.idea.avd.glassespairing.LaunchState.Booting
import com.android.tools.idea.avd.glassespairing.LaunchState.Launching
import com.android.tools.idea.avd.glassespairing.LaunchState.Ready
import com.android.tools.idea.deviceprovisioner.GlassesInteractivePairableDeviceHandle
import com.android.tools.idea.flags.StudioFlags
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.google.protobuf.Message.Builder
import com.google.wireless.android.play.playlog.proto.ClientAnalytics
import com.google.wireless.android.sdk.stats.AndroidStudioEvent
import com.google.wireless.android.sdk.stats.GlassesPairingEvent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.testFramework.ApplicationRule
import com.intellij.testFramework.TemporaryDirectory
import com.intellij.testFramework.runInEdtAndWait
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.ExperimentalTime
import kotlin.time.measureTime
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.mock

class GlassesPairingWizardTest {
  @get:Rule val temporaryDirectoryRule = TemporaryDirectory()
  @get:Rule val applicationRule = ApplicationRule()
  @get:Rule val composeTestRule = createStudioComposeTestRule()
  @get:Rule val pairingWizardFlagRule = FlagRule(StudioFlags.AI_GLASSES_PHONE_EMULATOR_PAIRING_WIZARD_ENABLED, true)

  /** [GlassesPairingWizard.showCore] is @UiThread and production calls it on the EDT, so run the test body there. */
  private fun runTestOnEdt(testBody: suspend TestScope.() -> Unit) = runInEdtAndWait { runTest(testBody = testBody) }

  @After
  fun tearDown() {
    GlassesPairingWizard.resetForTesting()
  }

  @Test
  fun testGlassesPairingWizard() {
    val coroutineScope = CoroutineScope(UnconfinedTestDispatcher())
    val tracker = TestTracker()
    UsageTracker.setWriterForTest(tracker)

    try {
      val mediumPhone =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "p0",
          coroutineScope,
          DeviceState.Connected(
            properties =
              DeviceProperties.buildForTest {
                icon = EmptyIcon.DEFAULT
                manufacturer = "Google"
                model = "Medium Phone"
                deviceType = DeviceType.HANDHELD
                androidVersion = AndroidVersion(36, 1)
              },
            connectedDevice = mock<ConnectedDevice>(),
            isTransitioning = true,
            isReady = false,
            status = "Online",
          ),
        )
      val phone =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "p1",
          coroutineScope,
          DeviceState.Connected(
            properties =
              DeviceProperties.buildForTest {
                icon = EmptyIcon.DEFAULT
                manufacturer = "Google"
                model = "Pixel 9"
                deviceType = DeviceType.HANDHELD
                androidVersion = AndroidVersion(36, 1)
              },
            connectedDevice = mock<ConnectedDevice>(),
            isTransitioning = true,
            isReady = false,
            status = "Online",
          ),
        )
      val glasses =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "g1",
          coroutineScope,
          DeviceState.Connected(
            properties =
              DeviceProperties.buildForTest {
                icon = EmptyIcon.DEFAULT
                manufacturer = "Google"
                model = "Audio glasses"
                deviceType = DeviceType.AI_GLASSES
                androidVersion = AndroidVersion(36, 1)
              },
            connectedDevice = mock<ConnectedDevice>(),
            isTransitioning = true,
            isReady = false,
            status = "Online",
          ),
        )
      val devicesFlow = MutableStateFlow(listOf(mediumPhone, phone, glasses))

      val pairingFlow = MutableStateFlow<PairingState>(PairingState.NotStarted)
      val pairer =
        object : GlassesPairer {
          override fun pair(g: DeviceHandle, p: DeviceHandle, project: Project?, onMacRetrieved: (String) -> Unit): Flow<PairingState> {
            assertThat(g).isSameAs(glasses)
            assertThat(p).isSameAs(phone)
            return pairingFlow
          }
        }

      val glassesWizard = GlassesPairingWizard(null, coroutineScope, devicesFlow, glasses, pairer, { true })
      val wizard = TestComposeWizard { with(glassesWizard) { SelectDevicePage() } }

      composeTestRule.setContent { wizard.Content() }

      composeTestRule.onNodeWithText("Select a device", substring = true).assertIsDisplayed()
      assertThat(glassesWizard.phoneHandle).isEqualTo(mediumPhone)
      composeTestRule.onNodeWithText("Next").assertIsEnabled()
      assertThat(tracker.events).doesNotContain(GlassesPairingEvent.EventKind.PAIRING_DEVICE_SELECTED)
      composeTestRule.onNodeWithText("Google Pixel 9").performClick()

      // Verify selection event
      assertThat(tracker.events).contains(GlassesPairingEvent.EventKind.PAIRING_DEVICE_SELECTED)
      assertThat(glassesWizard.phoneHandle).isEqualTo(phone)
      assertThat(glassesWizard.glassesHandle).isEqualTo(glasses)

      composeTestRule.onNodeWithText("Next").performClick()

      // Verify initiated event
      assertThat(tracker.events).contains(GlassesPairingEvent.EventKind.PAIRING_INITIATED)

      pairingFlow.value = PairingState.Launching("Pixel 9", Booting, "Audio glasses", Booting)

      composeTestRule.onNodeWithText("Starting Pixel 9 and Audio glasses...").assertIsDisplayed()
      composeTestRule.onNodeWithText("Booting Audio glasses system image...").assertIsDisplayed()

      pairingFlow.value = PairingState.Pairing("Initiating pairing with Pixel 9 and Audio glasses...")
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithText("Establishing pairing...").assertIsDisplayed()
      composeTestRule.onNodeWithText("Initiating pairing with Pixel 9 and Audio glasses...").assertIsDisplayed()

      pairingFlow.value = PairingState.AwaitingAuthorization("Pixel 9")
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithText("Accept Companion app Permissions on Pixel 9").assertIsDisplayed()
      composeTestRule.onNodeWithText("Grant Companion app permissions on Google Pixel 9 to continue...").assertIsDisplayed()

      pairingFlow.value = PairingState.GlassesCoreConnecting("Pixel 9")
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithText("Accept XR Services Permissions on Pixel 9").assertIsDisplayed()
      composeTestRule.onNodeWithText("Allow XR Services permissions on Google Pixel 9 to complete pairing").assertIsDisplayed()

      pairingFlow.value = PairingState.GlassesCoreConnected("Pixel 9")
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithText("Finishing pairing with Pixel 9...").assertIsDisplayed()

      pairingFlow.value = PairingState.Complete("Pixel 9", "Audio glasses")

      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithText("Successfully paired Pixel 9 with Audio glasses").assertIsDisplayed()

      // Verify success event
      assertThat(tracker.events).contains(GlassesPairingEvent.EventKind.SHOW_SUCCESSFUL_PAIRING)

      composeTestRule.onNodeWithText("Previous").assertIsNotEnabled()
      composeTestRule.onNodeWithText("Cancel").assertIsNotEnabled()
      composeTestRule.onNodeWithText("Finish").assertIsEnabled().performClick()

      wizard.awaitClose()
    } finally {
      coroutineScope.cancel()
      UsageTracker.cleanAfterTesting()
    }
  }

  @Test
  fun testLaunchAvds(): Unit = runTest {
    val glasses = TestDeviceHandle(this@runTest, "G", activationDelay = 8.seconds, bootDelay = 5.seconds)
    val phone = TestDeviceHandle(this@runTest, "P", activationDelay = 8.seconds, bootDelay = 5.seconds)

    val states = launchGlassesAndPhone(glasses, phone).toList()

    assertThat(states)
      .containsExactly(
        createLaunchingState(phone = Launching, glasses = Launching),
        createLaunchingState(phone = Booting, glasses = Booting),
        createLaunchingState(phone = Ready, glasses = Ready),
      )
      .inOrder()
  }

  @OptIn(ExperimentalTime::class)
  @Test
  fun testLaunchAvds_glassesAlreadyRunning(): Unit = runTest {
    val glasses = TestDeviceHandle(this@runTest, "G", activationDelay = 0.seconds)
    val phone = TestDeviceHandle(this@runTest, "P", activationDelay = 4.seconds, bootDelay = 4.seconds)

    glasses.activationAction!!.activate()

    val duration = testTimeSource.measureTime {
      val states = launchGlassesAndPhone(glasses, phone).toList()

      assertThat(states)
        .containsExactly(
          createLaunchingState(phone = Launching, glasses = Ready),
          createLaunchingState(phone = Booting, glasses = Ready),
          createLaunchingState(phone = Ready, glasses = Ready),
        )
        .inOrder()
    }

    assertThat(duration).isLessThan(9.seconds)
  }

  @OptIn(ExperimentalTime::class)
  @Test
  fun testPairingTimeout() = runTest {
    val coroutineScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
    val tracker = TestTracker()
    UsageTracker.setWriterForTest(tracker)

    try {
      val phone =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "p1",
          coroutineScope,
          DeviceState.Disconnected(
            DeviceProperties.buildForTest {
              icon = EmptyIcon.DEFAULT
              manufacturer = "Google"
              model = "Pixel 9"
              deviceType = DeviceType.HANDHELD
              androidVersion = AndroidVersion(36, 1)
            }
          ),
        )
      val glasses =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "g1",
          coroutineScope,
          DeviceState.Disconnected(
            DeviceProperties.buildForTest {
              icon = EmptyIcon.DEFAULT
              manufacturer = "Google"
              model = "Audio glasses"
              deviceType = DeviceType.AI_GLASSES
              androidVersion = AndroidVersion(36, 1)
            }
          ),
        )
      val devicesFlow = MutableStateFlow(listOf(phone, glasses))

      val pairer =
        object : GlassesPairer {
          override fun pair(g: DeviceHandle, p: DeviceHandle, project: Project?, onMacRetrieved: (String) -> Unit): Flow<PairingState> =
            flow {
              delay(Long.MAX_VALUE)
            }
        }

      val glassesWizard = GlassesPairingWizard(null, coroutineScope, devicesFlow, glasses, pairer, { true })
      val wizard = TestComposeWizard { with(glassesWizard) { SelectDevicePage() } }

      composeTestRule.setContent { wizard.Content() }

      // Disable auto advance so we can control it explicitly
      composeTestRule.mainClock.autoAdvance = false

      composeTestRule.onNodeWithText("Google Pixel 9").performClick()
      composeTestRule.onNodeWithText("Next").performClick()

      // Give it time to start the flow
      composeTestRule.mainClock.advanceTimeBy(1000)
      testScheduler.advanceTimeBy(1000)

      // Now advance by 15 minutes to trigger the timeout
      testScheduler.advanceTimeBy(15.minutes.inWholeMilliseconds + 1000)
      composeTestRule.mainClock.advanceTimeBy(15.minutes.inWholeMilliseconds + 1000)
      composeTestRule.mainClock.advanceTimeByFrame()

      composeTestRule.onNodeWithText("Pairing timed out").assertIsDisplayed()
      composeTestRule.onNodeWithText("The pairing process timed out.").assertIsDisplayed()

      composeTestRule.onNodeWithText("Cancel").performClick()
      wizard.awaitClose()
    } finally {
      coroutineScope.cancel()
      UsageTracker.cleanAfterTesting()
    }
  }

  @Test
  fun testPairingErrors() {
    val coroutineScope = CoroutineScope(UnconfinedTestDispatcher())
    val tracker = TestTracker()
    UsageTracker.setWriterForTest(tracker)

    try {
      val phone =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "p1",
          coroutineScope,
          DeviceState.Disconnected(
            DeviceProperties.buildForTest {
              icon = EmptyIcon.DEFAULT
              manufacturer = "Google"
              model = "Pixel 9"
              deviceType = DeviceType.HANDHELD
              androidVersion = AndroidVersion(36, 1)
            }
          ),
        )
      val glasses =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "g1",
          coroutineScope,
          DeviceState.Disconnected(
            DeviceProperties.buildForTest {
              icon = EmptyIcon.DEFAULT
              manufacturer = "Google"
              model = "Audio glasses"
              deviceType = DeviceType.AI_GLASSES
              androidVersion = AndroidVersion(36, 1)
            }
          ),
        )
      val devicesFlow = MutableStateFlow(listOf(phone, glasses))

      val pairingFlow = MutableStateFlow<PairingState>(PairingState.NotStarted)
      val pairer =
        object : GlassesPairer {
          override fun pair(g: DeviceHandle, p: DeviceHandle, project: Project?, onMacRetrieved: (String) -> Unit): Flow<PairingState> {
            return pairingFlow
          }
        }

      val glassesWizard = GlassesPairingWizard(null, coroutineScope, devicesFlow, glasses, pairer, { true })
      val wizard = TestComposeWizard { with(glassesWizard) { SelectDevicePage() } }

      composeTestRule.setContent { wizard.Content() }

      // Select device and start
      composeTestRule.onNodeWithText("Google Pixel 9").performClick()
      composeTestRule.onNodeWithText("Next").performClick()

      // 1. Test UI_CDM_ASSOCIATION_FAILED
      pairingFlow.value =
        PairingState.Error(
          heading = "Error pairing Audio glasses",
          detailText = "Failed to create companion device association between Pixel 9 and Audio glasses.",
        )
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithText("Error pairing Audio glasses").assertIsDisplayed()
      composeTestRule.onNodeWithText("Failed to create companion device association between Pixel 9 and Audio glasses.").assertIsDisplayed()
      tracker.events.clear()

      // 2. Test WORKER_GLASSES_CORE_CONNECTION_FAILED
      pairingFlow.value =
        PairingState.Error(
          heading = "Error pairing Audio glasses",
          detailText = "Failed to connect Audio glasses to XR Services on Pixel 9. Please make sure to accept all permissions on Pixel 9.",
        )
      composeTestRule.waitForIdle()
      composeTestRule
        .onNodeWithText("Failed to connect Audio glasses to XR Services on Pixel 9. Please make sure to accept all permissions on Pixel 9.")
        .assertIsDisplayed()
      tracker.events.clear()

      // 3. Test WORKER_BOND_FAILED
      pairingFlow.value =
        PairingState.Error(
          heading = "Error pairing Audio glasses",
          detailText = "Failed to create a Bluetooth bond between Pixel 9 and Audio glasses.",
        )
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithText("Failed to create a Bluetooth bond between Pixel 9 and Audio glasses.").assertIsDisplayed()

      composeTestRule.onNodeWithText("Cancel").performClick()
      wizard.awaitClose()
    } finally {
      coroutineScope.cancel()
      UsageTracker.cleanAfterTesting()
    }
  }

  @Test
  fun testShowEnforcesSingleInstance() = runTestOnEdt {
    val coroutineScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
    val devicesFlow = MutableStateFlow(emptyList<DeviceHandle>())
    val glasses =
      FakeDeviceProvisionerPlugin.FakeDeviceHandle(
        "g1",
        coroutineScope,
        DeviceState.Disconnected(
          DeviceProperties.buildForTest {
            icon = EmptyIcon.DEFAULT
            manufacturer = "Google"
            model = "Audio glasses"
            deviceType = DeviceType.AI_GLASSES
            androidVersion = AndroidVersion(36, 1)
          }
        ),
      )

    val controller1 = TestWizardController()
    val controller2 = TestWizardController()
    val controllers = mutableListOf(controller1, controller2)

    val job1 = launch { GlassesPairingWizard.showCore(null, null, devicesFlow, glasses) { _, _, _, _, _, _ -> controllers.removeAt(0) } }

    // Wait for first wizard to be active
    yieldUntil { controller1.showCalled }
    assertThat(controller1.showCalled).isTrue()

    // Try to show again for same glasses
    val result2 = GlassesPairingWizard.showCore(null, null, devicesFlow, glasses) { _, _, _, _, _, _ -> controllers.removeAt(0) }

    assertThat(result2).isNull()
    assertThat(controller2.showCalled).isFalse()

    // Close first wizard
    controller1.close(false)
    job1.join()
  }

  @Test
  fun testShowRejectsMultipleDevices() = runTestOnEdt {
    val coroutineScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
    val devicesFlow = MutableStateFlow(emptyList<DeviceHandle>())
    val glasses1 =
      FakeDeviceProvisionerPlugin.FakeDeviceHandle(
        "g1",
        coroutineScope,
        DeviceState.Disconnected(
          DeviceProperties.buildForTest {
            icon = EmptyIcon.DEFAULT
            manufacturer = "Google"
            model = "Audio glasses 1"
            deviceType = DeviceType.AI_GLASSES
            androidVersion = AndroidVersion(36, 1)
          }
        ),
      )
    val glasses2 =
      FakeDeviceProvisionerPlugin.FakeDeviceHandle(
        "g2",
        coroutineScope,
        DeviceState.Disconnected(
          DeviceProperties.buildForTest {
            icon = EmptyIcon.DEFAULT
            manufacturer = "Google"
            model = "Audio glasses 2"
            deviceType = DeviceType.AI_GLASSES
            androidVersion = AndroidVersion(36, 1)
          }
        ),
      )

    val controller1 = TestWizardController()
    val controller2 = TestWizardController()
    val controllers = mutableListOf(controller1, controller2)

    val job1 = launch { GlassesPairingWizard.showCore(null, null, devicesFlow, glasses1) { _, _, _, _, _, _ -> controllers.removeAt(0) } }

    yieldUntil { controller1.showCalled }
    assertThat(controller1.showCalled).isTrue()

    // Second launch should return null immediately
    val result2 = GlassesPairingWizard.showCore(null, null, devicesFlow, glasses2) { _, _, _, _, _, _ -> controllers.removeAt(0) }

    assertThat(result2).isNull()
    assertThat(controller2.showCalled).isFalse()

    controller1.close(false)
    job1.join()
  }

  @Test
  fun testIsAnyWizardOpen() = runTestOnEdt {
    val coroutineScope = CoroutineScope(UnconfinedTestDispatcher())
    val devicesFlow = MutableStateFlow(emptyList<DeviceHandle>())
    val glasses =
      FakeDeviceProvisionerPlugin.FakeDeviceHandle(
        "g1",
        coroutineScope,
        DeviceState.Disconnected(
          DeviceProperties.buildForTest {
            icon = EmptyIcon.DEFAULT
            manufacturer = "Google"
            model = "Audio glasses"
            deviceType = DeviceType.AI_GLASSES
            androidVersion = AndroidVersion(36, 1)
          }
        ),
      )

    val controller = TestWizardController()
    val controllers = mutableListOf(controller)
    val lockService = ApplicationManager.getApplication().getService(GlassesPairingLockService::class.java)

    assertThat(lockService.isWizardOpen.value).isFalse()

    val job = launch { GlassesPairingWizard.showCore(null, null, devicesFlow, glasses) { _, _, _, _, _, _ -> controllers.removeAt(0) } }

    yieldUntil { lockService.isWizardOpen.value }
    assertThat(lockService.isWizardOpen.value).isTrue()

    controller.close(false)
    job.join()

    assertThat(lockService.isWizardOpen.value).isFalse()
  }

  @Test
  fun testCreateDeviceButton() = runTest {
    val wizardScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
    val tracker = TestTracker()
    UsageTracker.setWriterForTest(tracker)

    val avdRoot = temporaryDirectoryRule.newPath()
    try {
      val phoneAvd =
        AvdInfo(
          iniFile = avdRoot.resolve("Pixel_9.ini"),
          dataFolderPath = avdRoot.resolve("Pixel_9.avd"),
          systemImage = null,
          properties =
            mapOf(ConfigKey.DISPLAY_NAME to "Pixel 9", ConfigKey.TARGET to AndroidTargetHash.getPlatformHashString(AndroidVersion(36))),
        )

      val phoneProps =
        LocalEmulatorProperties.build(phoneAvd) {
          icon = EmptyIcon.DEFAULT
          isAiGlassesCompatible = true
        }

      val phone = FakeDeviceProvisionerPlugin.FakeDeviceHandle("p1", this, DeviceState.Disconnected(phoneProps))
      val glasses =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "g1",
          wizardScope,
          DeviceState.Disconnected(
            DeviceProperties.buildForTest {
              icon = EmptyIcon.DEFAULT
              manufacturer = "Google"
              model = "Audio glasses"
              deviceType = DeviceType.AI_GLASSES
              androidVersion = AndroidVersion(36, 1)
            }
          ),
        )
      val devicesFlow = MutableStateFlow(listOf(phone, glasses))

      val newAvd =
        AvdInfo(
          iniFile = avdRoot.resolve("New_Phone.ini"),
          dataFolderPath = avdRoot.resolve("New_Phone.avd"),
          systemImage = null,
          properties =
            mapOf(ConfigKey.DISPLAY_NAME to "New Phone", ConfigKey.TARGET to AndroidTargetHash.getPlatformHashString(AndroidVersion(36))),
        )

      val newPhoneProps =
        LocalEmulatorProperties.build(newAvd) {
          icon = EmptyIcon.DEFAULT
          isAiGlassesCompatible = true
        }

      val newPhone = FakeDeviceProvisionerPlugin.FakeDeviceHandle("New_Phone", this, DeviceState.Disconnected(newPhoneProps))

      val addDeviceDialog = AddDeviceDialog { _, _, _, _ ->
        // Update devicesFlow when dialog "finishes"
        devicesFlow.value = listOf(phone, glasses, newPhone)
        newAvd
      }

      val glassesWizard =
        GlassesPairingWizard(
          null,
          wizardScope,
          devicesFlow,
          glasses,
          addDeviceDialog = addDeviceDialog,
          avdScanner = { mock<AbstractAvdScanner>() },
        )
      val wizard = TestComposeWizard { with(glassesWizard) { SelectDevicePage() } }

      composeTestRule.setContent { wizard.Content() }

      composeTestRule.onNodeWithText("Create a new compatible device").performClick()

      // The onClick handler is running in 'coroutineScope' (which is 'this').
      // Since it's StandardTestDispatcher, it needs help to progress.
      composeTestRule.waitUntil(10000) {
        testScheduler.runCurrent()
        try {
          composeTestRule.onNodeWithText("New Phone").assertIsDisplayed()
          composeTestRule.onNodeWithText("Next").assertIsEnabled()
          assertThat(glassesWizard.phoneHandle).isEqualTo(newPhone)
          true
        } catch (e: AssertionError) {
          false
        }
      }
      assertThat(tracker.events).doesNotContain(GlassesPairingEvent.EventKind.PAIRING_DEVICE_SELECTED)
    } finally {
      wizardScope.cancel()
      UsageTracker.cleanAfterTesting()
    }
  }

  @Test
  fun testGlassesPairingWizard_withPreselectedPhone() = runTest {
    val coroutineScope = CoroutineScope(UnconfinedTestDispatcher())
    val tracker = TestTracker()
    UsageTracker.setWriterForTest(tracker)

    try {
      val phone =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "p1",
          coroutineScope,
          DeviceState.Connected(
            properties =
              DeviceProperties.buildForTest {
                icon = EmptyIcon.DEFAULT
                manufacturer = "Google"
                model = "Pixel 9"
                deviceType = DeviceType.HANDHELD
                androidVersion = AndroidVersion(36, 1)
              },
            connectedDevice = mock<ConnectedDevice>(),
            isTransitioning = false,
            isReady = true,
            status = "Online",
          ),
        )
      val glasses =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "g1",
          coroutineScope,
          DeviceState.Connected(
            properties =
              DeviceProperties.buildForTest {
                icon = EmptyIcon.DEFAULT
                manufacturer = "Google"
                model = "Audio glasses"
                deviceType = DeviceType.AI_GLASSES
                androidVersion = AndroidVersion(36, 1)
              },
            connectedDevice = mock<ConnectedDevice>(),
            isTransitioning = false,
            isReady = true,
            status = "Online",
          ),
        )
      val devicesFlow = MutableStateFlow(listOf(phone, glasses))

      val pairingFlow = MutableStateFlow<PairingState>(PairingState.NotStarted)
      var pairCalled = false
      val pairer =
        object : GlassesPairer {
          override fun pair(g: DeviceHandle, p: DeviceHandle, project: Project?, onMacRetrieved: (String) -> Unit): Flow<PairingState> {
            assertThat(g).isSameAs(glasses)
            assertThat(p).isSameAs(phone)
            pairCalled = true
            return pairingFlow
          }
        }

      val glassesWizard =
        GlassesPairingWizard(
          project = null,
          coroutineScope = coroutineScope,
          devicesFlow = devicesFlow,
          initialGlassesHandle = glasses,
          initialPhoneHandle = phone,
          pairer = pairer,
          isCompatible = { true },
        )
      val wizard = TestComposeWizard { with(glassesWizard) { PreselectedPairingPage(glassesHandle = glasses, phoneHandle = phone) } }

      composeTestRule.setContent { wizard.Content() }

      composeTestRule.onNodeWithText("Select a device", substring = true).assertDoesNotExist()
      composeTestRule.onNodeWithText("Preparing", substring = true).assertIsDisplayed()

      yieldUntil { pairCalled }
      assertThat(pairCalled).isTrue()

      pairingFlow.value = PairingState.Pairing("Initiating pairing...")
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithText("Establishing pairing...", substring = true).assertIsDisplayed()

      pairingFlow.value = PairingState.Complete("Pixel 9", "Audio glasses")
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithText("Successfully paired Pixel 9 with Audio glasses").assertIsDisplayed()

      composeTestRule.onNodeWithText("Finish").assertIsEnabled().performClick()
      wizard.awaitClose()
    } finally {
      coroutineScope.cancel()
      UsageTracker.cleanAfterTesting()
    }
  }

  @Test
  fun testSelectGlassesPage_greysOutAlreadyPairedGlasses() = runTest {
    val coroutineScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
    val tracker = TestTracker()
    UsageTracker.setWriterForTest(tracker)

    try {
      val phone =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "p1",
          coroutineScope,
          DeviceState.Connected(
            properties =
              DeviceProperties.buildForTest {
                icon = EmptyIcon.DEFAULT
                manufacturer = "Google"
                model = "Pixel 9"
                deviceType = DeviceType.HANDHELD
                androidVersion = AndroidVersion(36, 1)
              },
            connectedDevice = mock<ConnectedDevice>(),
            isTransitioning = false,
            isReady = true,
            status = "Online",
          ),
        )

      val pairedGlasses =
        FakeGlassesInteractivePairableDeviceHandle(
          FakeDeviceProvisionerPlugin.FakeDeviceHandle(
            "g1",
            coroutineScope,
            DeviceState.Connected(
              properties =
                DeviceProperties.buildForTest {
                  icon = EmptyIcon.DEFAULT
                  manufacturer = "Google"
                  model = "Paired Glasses"
                  deviceType = DeviceType.AI_GLASSES
                  androidVersion = AndroidVersion(36, 1)
                  pairedPhoneId = phone.id // Paired to the initiating phone
                },
              connectedDevice = mock<ConnectedDevice>(),
              isTransitioning = false,
              isReady = true,
              status = "Online",
            ),
          )
        )

      val otherPairedGlasses =
        FakeGlassesInteractivePairableDeviceHandle(
          FakeDeviceProvisionerPlugin.FakeDeviceHandle(
            "g2",
            coroutineScope,
            DeviceState.Connected(
              properties =
                DeviceProperties.buildForTest {
                  icon = EmptyIcon.DEFAULT
                  manufacturer = "Google"
                  model = "Other Paired Glasses"
                  deviceType = DeviceType.AI_GLASSES
                  androidVersion = AndroidVersion(36, 1)
                  pairedPhoneId = DeviceId("Test", false, "other_phone") // Paired to a different phone
                },
              connectedDevice = mock<ConnectedDevice>(),
              isTransitioning = false,
              isReady = true,
              status = "Online",
            ),
          )
        )

      val unpairedGlasses =
        FakeGlassesInteractivePairableDeviceHandle(
          FakeDeviceProvisionerPlugin.FakeDeviceHandle(
            "g3",
            coroutineScope,
            DeviceState.Connected(
              properties =
                DeviceProperties.buildForTest {
                  icon = EmptyIcon.DEFAULT
                  manufacturer = "Google"
                  model = "Unpaired Glasses"
                  deviceType = DeviceType.AI_GLASSES
                  androidVersion = AndroidVersion(36, 1)
                  pairedPhoneId = null // Unpaired
                },
              connectedDevice = mock<ConnectedDevice>(),
              isTransitioning = false,
              isReady = true,
              status = "Online",
            ),
          )
        )

      val devicesFlow = MutableStateFlow<List<DeviceHandle>>(listOf(phone, pairedGlasses))

      val glassesWizard =
        GlassesPairingWizard(
          project = null,
          coroutineScope = coroutineScope,
          devicesFlow = devicesFlow,
          initialGlassesHandle = null, // Phone-First flow
          initialPhoneHandle = phone, // Initiating phone is 'phone'
          pairer = mock<GlassesPairer>(),
          isCompatible = { true },
        )
      val wizard = TestComposeWizard { with(glassesWizard) { SelectGlassesPage() } }

      composeTestRule.setContent { wizard.Content() }
      composeTestRule.waitForIdle()

      composeTestRule.onNodeWithText("Already paired to this phone").assertIsDisplayed()
      composeTestRule.onNodeWithText("Google Paired Glasses").performClick()
      composeTestRule.onNodeWithText("Next").assertIsNotEnabled()
      assertThat(glassesWizard.glassesHandle).isNull()

      val onlineUnpairedState = unpairedGlasses.state
      (unpairedGlasses.delegate as FakeDeviceProvisionerPlugin.FakeDeviceHandle).stateFlow.value =
        DeviceState.Disconnected(onlineUnpairedState.properties)
      devicesFlow.value = listOf(phone, pairedGlasses, otherPairedGlasses, unpairedGlasses)
      composeTestRule.waitForIdle()
      assertThat(glassesWizard.glassesHandle).isEqualTo(otherPairedGlasses)

      devicesFlow.value = listOf(phone, pairedGlasses)
      composeTestRule.waitForIdle()
      assertThat(glassesWizard.glassesHandle).isNull()

      (unpairedGlasses.delegate as FakeDeviceProvisionerPlugin.FakeDeviceHandle).stateFlow.value = onlineUnpairedState
      devicesFlow.value = listOf(phone, pairedGlasses, otherPairedGlasses, unpairedGlasses)
      composeTestRule.waitForIdle()
      composeTestRule.onNodeWithText("Already paired").assertIsDisplayed()
      composeTestRule.onNodeWithText("Next").assertIsEnabled()
      assertThat(glassesWizard.glassesHandle).isEqualTo(unpairedGlasses)
      assertThat(tracker.events).doesNotContain(GlassesPairingEvent.EventKind.PAIRING_DEVICE_SELECTED)

      composeTestRule.onNodeWithText("Google Paired Glasses").performClick()
      assertThat(glassesWizard.glassesHandle).isEqualTo(unpairedGlasses)

      composeTestRule.onNodeWithText("Google Other Paired Glasses").performClick()
      composeTestRule.onNodeWithText("Next").assertIsEnabled()
      assertThat(glassesWizard.glassesHandle).isEqualTo(otherPairedGlasses)
      assertThat(tracker.events).contains(GlassesPairingEvent.EventKind.PAIRING_DEVICE_SELECTED)

      composeTestRule.onNodeWithText("Google Unpaired Glasses").performClick()
      composeTestRule.onNodeWithText("Next").assertIsEnabled()
      assertThat(glassesWizard.phoneHandle).isEqualTo(phone)
      assertThat(glassesWizard.glassesHandle).isEqualTo(unpairedGlasses)

      wizard.close()
      wizard.awaitClose()
    } finally {
      coroutineScope.cancel()
      UsageTracker.cleanAfterTesting()
    }
  }

  @Test
  fun testPairingIllustrationsHaveDarkVariants() {
    for (name in listOf("glasses_pairing_bridge", "glasses_pairing_success", "glasses_pairing_error")) {
      for (path in listOf("/screens/$name.svg", "/screens/${name}_dark.svg")) {
        assertWithMessage(path).that(GlassesPairingWizard::class.java.getResource(path)).isNotNull()
      }
    }
  }

  @Test
  fun testShowCoreReturnsResultWhenWindowClosedInCompleteState() = runTest {
    val coroutineScope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
    try {
      val phone =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "phone_1",
          coroutineScope,
          DeviceState.Connected(
            properties =
              DeviceProperties.buildForTest {
                icon = EmptyIcon.DEFAULT
                manufacturer = "Google"
                model = "Pixel Phone"
                deviceType = DeviceType.HANDHELD
                androidVersion = AndroidVersion(37, 0)
              },
            connectedDevice = mock<ConnectedDevice>(),
            isTransitioning = false,
            isReady = true,
            status = "Online",
          ),
        )
      val glasses =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "glasses_1",
          coroutineScope,
          DeviceState.Connected(
            properties =
              DeviceProperties.buildForTest {
                icon = EmptyIcon.DEFAULT
                manufacturer = "Google"
                model = "Display Glasses"
                deviceType = DeviceType.AI_GLASSES
                androidVersion = AndroidVersion(36, 1)
              },
            connectedDevice = mock<ConnectedDevice>(),
            isTransitioning = false,
            isReady = true,
            status = "Online",
          ),
        )
      val devicesFlow = MutableStateFlow(listOf<DeviceHandle>(phone, glasses))
      val pairer =
        object : GlassesPairer {
          override fun pair(
            glasses: DeviceHandle,
            phone: DeviceHandle,
            project: Project?,
            onMacRetrieved: (String) -> Unit,
          ): Flow<PairingState> = flow {
            onMacRetrieved("00:11:22:33:44:55")
            emit(PairingState.Complete("Pixel Phone", "Display Glasses"))
          }
        }
      val controller = TestWizardController()
      val testWizard = CompletableDeferred<TestComposeWizard>()
      // showCore is @UiThread (production calls it on the EDT); the compose test rule is still driven from the test thread.
      val resultDeferred =
        coroutineScope.async(Dispatchers.EDT) {
          GlassesPairingWizard.showCore(
            parent = null,
            project = null,
            devicesFlow = devicesFlow,
            glassesHandle = glasses,
            phoneHandle = phone,
            pairer = pairer,
            isCompatible = { true },
          ) { _, _, _, _, _, content ->
            testWizard.complete(TestComposeWizard { content() })
            controller
          }
        }
      val wizard = testWizard.await()
      composeTestRule.setContent { wizard.Content() }
      composeTestRule.waitForIdle()
      // Simulate closing the wizard window via the titlebar X button (controller.show() returns false)
      controller.close(false)
      val result = resultDeferred.await()
      assertThat(result).isEqualTo(GlassesPairingResult(glasses = glasses, phone = phone, glassesMacAddress = "00:11:22:33:44:55"))
    } finally {
      coroutineScope.cancel()
    }
  }

  @Test
  fun testSelectDevicePage_defaultSelectionPrioritizesOnlineAndIgnoresIncompatible() = runTest {
    val coroutineScope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
    val tracker = TestTracker()
    UsageTracker.setWriterForTest(tracker)

    try {
      val glasses =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "g1",
          coroutineScope,
          DeviceState.Connected(
            properties =
              DeviceProperties.buildForTest {
                icon = EmptyIcon.DEFAULT
                manufacturer = "Google"
                model = "Audio glasses"
                deviceType = DeviceType.AI_GLASSES
                androidVersion = AndroidVersion(36, 1)
              },
            connectedDevice = mock<ConnectedDevice>(),
            isTransitioning = false,
            isReady = true,
            status = "Online",
          ),
        )
      val incompatiblePhone =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "p_incompat",
          coroutineScope,
          DeviceState.Connected(
            properties =
              DeviceProperties.buildForTest {
                icon = EmptyIcon.DEFAULT
                manufacturer = "Google"
                model = "Pixel 8"
                deviceType = DeviceType.HANDHELD
                androidVersion = AndroidVersion(36, 1)
              },
            connectedDevice = mock<ConnectedDevice>(),
            isTransitioning = false,
            isReady = true,
            status = "Online",
          ),
        )
      val offlinePhoneA =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "p_offline_a",
          coroutineScope,
          DeviceState.Disconnected(
            DeviceProperties.buildForTest {
              icon = EmptyIcon.DEFAULT
              manufacturer = "Google"
              model = "Medium Phone"
              deviceType = DeviceType.HANDHELD
              androidVersion = AndroidVersion(36, 1)
            }
          ),
        )
      val offlinePhoneB =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "p_offline_b",
          coroutineScope,
          DeviceState.Disconnected(
            DeviceProperties.buildForTest {
              icon = EmptyIcon.DEFAULT
              manufacturer = "Google"
              model = "Pixel 9 Pro"
              deviceType = DeviceType.HANDHELD
              androidVersion = AndroidVersion(36, 1)
            }
          ),
        )
      val onlinePhoneB =
        FakeDeviceProvisionerPlugin.FakeDeviceHandle(
          "p_online_b",
          coroutineScope,
          DeviceState.Connected(
            properties =
              DeviceProperties.buildForTest {
                icon = EmptyIcon.DEFAULT
                manufacturer = "Google"
                model = "Pixel 9 Pro"
                deviceType = DeviceType.HANDHELD
                androidVersion = AndroidVersion(36, 1)
              },
            connectedDevice = mock<ConnectedDevice>(),
            isTransitioning = false,
            isReady = true,
            status = "Online",
          ),
        )

      val devicesFlow = MutableStateFlow<List<DeviceHandle>>(listOf(glasses, incompatiblePhone))
      val glassesWizard =
        GlassesPairingWizard(
          project = null,
          coroutineScope = coroutineScope,
          devicesFlow = devicesFlow,
          initialGlassesHandle = glasses,
          pairer = mock<GlassesPairer>(),
          isCompatible = { it != incompatiblePhone },
        )
      val wizard = TestComposeWizard { with(glassesWizard) { SelectDevicePage(initialGlassesHandle = glasses) } }

      composeTestRule.setContent { wizard.Content() }
      composeTestRule.waitForIdle()

      composeTestRule.onNodeWithText("No compatible AVDs found.").assertIsDisplayed()
      assertThat(glassesWizard.phoneHandle).isNull()
      composeTestRule.onNodeWithText("Next").assertIsNotEnabled()

      devicesFlow.value = listOf(glasses, incompatiblePhone, offlinePhoneB, offlinePhoneA)
      composeTestRule.waitForIdle()
      assertThat(glassesWizard.phoneHandle).isEqualTo(offlinePhoneA)
      composeTestRule.onNodeWithText("Next").assertIsEnabled()

      devicesFlow.value = listOf(glasses, incompatiblePhone, offlinePhoneA, onlinePhoneB)
      composeTestRule.waitForIdle()
      assertThat(glassesWizard.phoneHandle).isEqualTo(offlinePhoneA)

      devicesFlow.value = listOf(glasses, incompatiblePhone, onlinePhoneB)
      composeTestRule.waitForIdle()
      assertThat(glassesWizard.phoneHandle).isEqualTo(onlinePhoneB)

      devicesFlow.value = listOf(glasses, incompatiblePhone)
      composeTestRule.waitForIdle()
      assertThat(glassesWizard.phoneHandle).isNull()
      composeTestRule.onNodeWithText("Next").assertIsNotEnabled()

      devicesFlow.value = listOf(glasses, incompatiblePhone, offlinePhoneA, onlinePhoneB)
      composeTestRule.waitForIdle()
      assertThat(glassesWizard.phoneHandle).isEqualTo(onlinePhoneB)
      composeTestRule.onNodeWithText("Next").assertIsEnabled()

      assertThat(tracker.events).doesNotContain(GlassesPairingEvent.EventKind.PAIRING_DEVICE_SELECTED)

      wizard.close()
      wizard.awaitClose()
    } finally {
      coroutineScope.cancel()
      UsageTracker.cleanAfterTesting()
    }
  }
}

private class TestWizardController : WizardController {
  val completion = CompletableDeferred<Boolean>()
  var showCalled = false

  override suspend fun show(): Boolean {
    showCalled = true
    return completion.await()
  }

  fun close(result: Boolean) {
    completion.complete(result)
  }
}

private class TestTracker : UsageTrackerWriter() {
  val events = CopyOnWriteArrayList<GlassesPairingEvent.EventKind>()

  override fun logDetails(logEvent: ClientAnalytics.LogEvent.Builder) {}

  override fun processEvent(studioEvent: AndroidStudioEvent.Builder): Builder {
    if (studioEvent.kind == AndroidStudioEvent.EventKind.GLASSES_PAIRING_EVENT) {
      events.add(studioEvent.glassesPairingEvent.kind)
    }

    return studioEvent
  }

  override fun close() {}

  override fun flush() {}
}

private class TestDeviceHandle(
  scope: CoroutineScope,
  val name: String,
  val activationDelay: Duration,
  val bootDelay: Duration = 0.seconds,
) :
  FakeDeviceProvisionerPlugin.FakeDeviceHandle(
    name,
    scope,
    initialState =
      DeviceState.Disconnected(
        DeviceProperties.buildForTest {
          model = name
          icon = EmptyIcon.DEFAULT
        }
      ),
  ) {
  override var activationAction: ActivationAction? =
    object : FakeDeviceProvisionerPlugin.FakeActivationAction() {
      override suspend fun activate() {
        delay(activationDelay)
        stateFlow.value =
          DeviceState.Connected(
            properties = state.properties,
            connectedDevice = mock<ConnectedDevice>(),
            isTransitioning = true,
            isReady = false,
            status = "Online",
          )
        scope.launch {
          delay(bootDelay)
          stateFlow.value =
            DeviceState.Connected(
              properties = state.properties,
              connectedDevice = mock<ConnectedDevice>(),
              isTransitioning = false,
              isReady = true,
              status = "Online",
            )
        }
      }
    }
}

private fun createLaunchingState(phone: LaunchState, glasses: LaunchState) =
  PairingState.Launching(phoneName = "P", phoneLaunchState = phone, glassesName = "G", glassesLaunchState = glasses)

private class FakeGlassesInteractivePairableDeviceHandle(
  val delegate: DeviceHandle,
  var pairEnabled: Boolean = true,
  var unpairEnabled: Boolean = true,
) : GlassesInteractivePairableDeviceHandle, DeviceHandle by delegate {
  override fun isPairGlassesEnabled() = pairEnabled

  override suspend fun pairGlasses(parent: java.awt.Component?, project: com.intellij.openapi.project.Project?) = true

  override fun isUnpairGlassesEnabled() = unpairEnabled

  override suspend fun unpairGlasses(parent: java.awt.Component?) {}
}
