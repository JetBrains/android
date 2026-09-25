/*
 * Copyright (C) 2020 The Android Open Source Project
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
package com.android.tools.idea.testartifacts.instrumented.testsuite.view

import com.android.sdklib.AndroidVersion
import com.android.tools.idea.testartifacts.instrumented.AndroidTestRunConfiguration
import com.android.tools.idea.testartifacts.instrumented.testsuite.api.AndroidTestResultStats
import com.android.tools.idea.testartifacts.instrumented.testsuite.api.AndroidTestResults
import com.android.tools.idea.testartifacts.instrumented.testsuite.api.TestResultsPsiElementProvider
import com.android.tools.idea.testartifacts.instrumented.testsuite.api.getFullTestCaseName
import com.android.tools.idea.testartifacts.instrumented.testsuite.logging.AndroidTestSuiteLogger
import com.android.tools.idea.testartifacts.instrumented.testsuite.model.AndroidDevice
import com.android.tools.idea.testartifacts.instrumented.testsuite.model.AndroidDeviceType
import com.android.tools.idea.testartifacts.instrumented.testsuite.model.AndroidTestCase
import com.android.tools.idea.testartifacts.instrumented.testsuite.model.AndroidTestCaseResult
import com.android.tools.idea.testartifacts.instrumented.testsuite.model.AndroidTestStep
import com.android.tools.idea.testartifacts.instrumented.testsuite.model.AndroidTestSuiteResult
import com.android.tools.idea.testartifacts.instrumented.testsuite.model.benchmark.BenchmarkOutput
import com.android.tools.idea.testartifacts.instrumented.testsuite.view.state.AndroidTestResultsUserPreferencesManager
import com.google.common.truth.Truth.assertThat
import com.google.wireless.android.sdk.stats.ParallelAndroidTestReportUiEvent
import com.intellij.execution.Location
import com.intellij.execution.PsiLocation
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.ide.ui.IdeUiService
import com.intellij.lang.jvm.JvmMethod
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataProvider
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.module.Module
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiMethod
import com.intellij.testFramework.DisposableRule
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.ProjectRule
import com.intellij.testFramework.RunsInEdt
import com.intellij.testFramework.TestApplicationManager
import com.intellij.ui.dualView.TreeTableView
import java.awt.event.MouseEvent
import java.io.File
import java.time.Duration
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import org.mockito.Mock
import org.mockito.Mockito
import org.mockito.Mockito.atLeast
import org.mockito.Mockito.isNull
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.junit.MockitoJUnit
import org.mockito.kotlin.eq
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

/** Unit tests for [AndroidTestResultsTableView]. */
@RunWith(JUnit4::class)
@RunsInEdt
class AndroidTestResultsTableViewTest {

  private val projectRule = ProjectRule()
  private val disposableRule = DisposableRule()
  @get:Rule val rules: RuleChain = RuleChain.outerRule(projectRule).around(EdtRule()).around(disposableRule)

  @get:Rule val mockitoJunitRule = MockitoJUnit.rule().strictness(Strictness.STRICT_STUBS)

  @Mock lateinit var mockListener: AndroidTestResultsTableListener
  @Mock lateinit var mockModule: Module
  @Mock lateinit var mockLogger: AndroidTestSuiteLogger
  @Mock lateinit var mockAndroidTestResultsUserPreferencesManager: AndroidTestResultsUserPreferencesManager
  @Mock lateinit var mockAndroidTestRunConfiguration: AndroidTestRunConfiguration

  @Mock lateinit var mockTestResultsPsiElementProvider: TestResultsPsiElementProvider

  // Workaround for Kotlin nullability check.
  // Mockito.argThat returns null for interface types.
  private fun argThat(matcher: (AndroidTestResults) -> Boolean): AndroidTestResults {
    Mockito.argThat(matcher)
    return object : AndroidTestResults {
      override val methodName: String = ""
      override val className: String = ""
      override val packageName: String = ""

      override fun getTestCaseResult(device: AndroidDevice): AndroidTestCaseResult? = null

      override fun getTestResultSummary(): AndroidTestCaseResult = AndroidTestCaseResult.SCHEDULED

      override fun getTestResultSummary(devices: List<AndroidDevice>): AndroidTestCaseResult = AndroidTestCaseResult.SCHEDULED

      override fun getTestResultSummaryText(devices: List<AndroidDevice>): String = ""

      override fun getResultStats(): AndroidTestResultStats = AndroidTestResultStats()

      override fun getResultStats(device: AndroidDevice): AndroidTestResultStats = AndroidTestResultStats()

      override fun getResultStats(devices: List<AndroidDevice>): AndroidTestResultStats = AndroidTestResultStats()

      override fun getLogcat(device: AndroidDevice): String = ""

      override fun getStartTime(device: AndroidDevice): Long? = null

      override fun getDuration(device: AndroidDevice): Duration? = null

      override fun getTotalDuration(): Duration = Duration.ZERO

      override fun getErrorStackTrace(device: AndroidDevice): String = ""

      override fun getBenchmark(device: AndroidDevice): BenchmarkOutput = BenchmarkOutput.Empty

      override fun getRetentionInfo(device: AndroidDevice): File? = null

      override fun getRetentionSnapshot(device: AndroidDevice): File? = null

      override fun getAdditionalTestArtifacts(device: AndroidDevice): Map<String, String> = mapOf()

      override fun getAllTestCases(): List<AndroidTestCase> = emptyList()
    }
  }

  private fun device(id: String, name: String): AndroidDevice {
    return AndroidDevice(id, name, name, AndroidDeviceType.LOCAL_EMULATOR, AndroidVersion(28))
  }

  private fun TreeTableView.getItem(index: Int): AndroidTestResults {
    return getValueAt(index, 0) as AndroidTestResults
  }

  private val TreeTableView.selectedObject: AndroidTestResults?
    get() = selection?.firstOrNull() as? AndroidTestResults

  @Test
  fun initialTable() {
    val table =
      AndroidTestResultsTableView(
        mockListener,
        projectRule.project,
        mockModule,
        mockLogger,
        mockAndroidTestResultsUserPreferencesManager,
        mockTestResultsPsiElementProvider,
      )

    // Assert columns.
    assertThat(table.getModelForTesting().columnInfos).hasLength(2)
    assertThat(table.getModelForTesting().columnInfos[0].name).isEqualTo("Tests")
    assertThat(table.getModelForTesting().columnInfos[1].name).isEqualTo("Duration")

    // Assert rows.
    assertThat(table.getTableViewForTesting().rowCount).isEqualTo(1) // Root aggregation row
  }

  @Test
  fun htmlShouldBeDisabledOnTableHeader() {
    val table =
      AndroidTestResultsTableView(
        mockListener,
        projectRule.project,
        mockModule,
        mockLogger,
        mockAndroidTestResultsUserPreferencesManager,
        mockTestResultsPsiElementProvider,
      )
    val headerRenderer = table.getTableViewForTesting().tableHeader.defaultRenderer
    val component =
      headerRenderer.getTableCellRendererComponent(table.getTableViewForTesting(), "Header Title", false, false, -1, 0)
        as javax.swing.JLabel
    assertThat(component.getClientProperty("html.disable")).isEqualTo(true)
  }

  @Test
  fun addDevice() {
    val table =
      AndroidTestResultsTableView(
        mockListener,
        projectRule.project,
        mockModule,
        mockLogger,
        mockAndroidTestResultsUserPreferencesManager,
        mockTestResultsPsiElementProvider,
      )

    table.addDevice(device("deviceId1", "deviceName1"))
    table.addDevice(device("deviceId2", "deviceName2"))

    assertThat(table.getModelForTesting().columnInfos).hasLength(5)
    assertThat(table.getModelForTesting().columnInfos[3].name).isEqualTo("deviceName1")
    assertThat(table.getModelForTesting().columnInfos[4].name).isEqualTo("deviceName2")

    // No rows are added until any test results come in (except for the root aggregation row).
    assertThat(table.getTableViewForTesting().rowCount).isEqualTo(1)
  }

  @Test
  fun addTestResults() {
    val table =
      AndroidTestResultsTableView(
        mockListener,
        projectRule.project,
        mockModule,
        mockLogger,
        mockAndroidTestResultsUserPreferencesManager,
        mockTestResultsPsiElementProvider,
      )
    val device1 = device("deviceId1", "deviceName1")
    val device2 = device("deviceId2", "deviceName2")
    val testcase1OnDevice1 = AndroidTestCase("testid1", "method1", "class1", "package1")
    val testcase2OnDevice1 = AndroidTestCase("testid2", "method2", "class2", "package2")
    val testcase1OnDevice2 = AndroidTestCase("testid1", "method1", "class1", "package1")

    table.addDevice(device1)
    table.addDevice(device2)
    table.addTestCase(device1, testcase1OnDevice1)
    table.addTestCase(device1, testcase2OnDevice1)
    table.addTestCase(device2, testcase1OnDevice2)

    // No test cases are finished yet.
    assertThat(table.getTableViewForTesting().rowCount).isEqualTo(5)
    assertThat(table.getTableViewForTesting().getItem(0).getFullTestCaseName()).isEqualTo("")
    assertThat(table.getTableViewForTesting().getItem(0).getTestResultSummary()).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(0).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(0).getTestCaseResult(device2)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(1).getFullTestCaseName()).isEqualTo("package1.class1.")
    assertThat(table.getTableViewForTesting().getItem(1).getTestResultSummary()).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(1).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(1).getTestCaseResult(device2)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(2).getFullTestCaseName()).isEqualTo("package1.class1.method1")
    assertThat(table.getTableViewForTesting().getItem(2).getTestResultSummary()).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(2).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(2).getTestCaseResult(device2)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(3).getFullTestCaseName()).isEqualTo("package2.class2.")
    assertThat(table.getTableViewForTesting().getItem(3).getTestResultSummary()).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(3).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(3).getTestCaseResult(device2)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(4).getFullTestCaseName()).isEqualTo("package2.class2.method2")
    assertThat(table.getTableViewForTesting().getItem(4).getTestResultSummary()).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(4).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(4).getTestCaseResult(device2)).isNull()

    // Let test case 1 and 2 finish on the device 1.
    testcase1OnDevice1.result = AndroidTestCaseResult.PASSED
    testcase2OnDevice1.result = AndroidTestCaseResult.FAILED

    assertThat(table.getTableViewForTesting().getItem(0).getTestResultSummary()).isEqualTo(AndroidTestCaseResult.FAILED)
    assertThat(table.getTableViewForTesting().getItem(0).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.FAILED)
    assertThat(table.getTableViewForTesting().getItem(0).getTestCaseResult(device2)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(1).getTestResultSummary()).isEqualTo(AndroidTestCaseResult.PASSED)
    assertThat(table.getTableViewForTesting().getItem(1).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.PASSED)
    assertThat(table.getTableViewForTesting().getItem(1).getTestCaseResult(device2)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(2).getTestResultSummary()).isEqualTo(AndroidTestCaseResult.PASSED)
    assertThat(table.getTableViewForTesting().getItem(2).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.PASSED)
    assertThat(table.getTableViewForTesting().getItem(2).getTestCaseResult(device2)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(3).getTestResultSummary()).isEqualTo(AndroidTestCaseResult.FAILED)
    assertThat(table.getTableViewForTesting().getItem(3).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.FAILED)
    assertThat(table.getTableViewForTesting().getItem(3).getTestCaseResult(device2)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(4).getTestResultSummary()).isEqualTo(AndroidTestCaseResult.FAILED)
    assertThat(table.getTableViewForTesting().getItem(4).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.FAILED)
    assertThat(table.getTableViewForTesting().getItem(4).getTestCaseResult(device2)).isNull()

    // Let test case 1 finish on the device 2.
    testcase1OnDevice2.result = AndroidTestCaseResult.PASSED

    assertThat(table.getTableViewForTesting().getItem(2).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.PASSED)
    assertThat(table.getTableViewForTesting().getItem(2).getTestCaseResult(device2)).isEqualTo(AndroidTestCaseResult.PASSED)
    assertThat(table.getTableViewForTesting().getItem(4).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.FAILED)
    assertThat(table.getTableViewForTesting().getItem(4).getTestCaseResult(device2)).isNull()
  }

  @Test
  fun addTestResultsWithLogcat() {
    val table =
      AndroidTestResultsTableView(
        mockListener,
        projectRule.project,
        mockModule,
        mockLogger,
        mockAndroidTestResultsUserPreferencesManager,
        mockTestResultsPsiElementProvider,
      )
    val device1 = device("deviceId1", "deviceName1")
    val device2 = device("deviceId2", "deviceName2")
    table.addDevice(device1)
    table.addDevice(device2)
    table.addTestCase(device1, AndroidTestCase("testid1", "method1", "class1", "package1", logcat = "logcatA"))
    table.addTestCase(device1, AndroidTestCase("testid2", "method2", "class1", "package1", logcat = "logcatB"))
    table.addTestCase(device1, AndroidTestCase("testid3", "method1", "class2", "package1", logcat = "logcatC"))
    table.addTestCase(device2, AndroidTestCase("testid1", "method1", "class1", "package1", logcat = "logcatD"))
    table.addTestCase(device2, AndroidTestCase("testid2", "method2", "class1", "package1", logcat = "logcatE"))
    table.addTestCase(device2, AndroidTestCase("testid3", "method1", "class2", "package1", logcat = "logcatF"))

    assertThat(table.getTableViewForTesting().getItem(0).getLogcat(device1)).isEqualTo("")
    assertThat(table.getTableViewForTesting().getItem(1).getLogcat(device1)).isEqualTo("")
    assertThat(table.getTableViewForTesting().getItem(2).getLogcat(device1)).isEqualTo("logcatA")
    assertThat(table.getTableViewForTesting().getItem(3).getLogcat(device1)).isEqualTo("logcatB")
    assertThat(table.getTableViewForTesting().getItem(4).getLogcat(device1)).isEqualTo("")
    assertThat(table.getTableViewForTesting().getItem(5).getLogcat(device1)).isEqualTo("logcatC")

    assertThat(table.getTableViewForTesting().getItem(0).getLogcat(device2)).isEqualTo("")
    assertThat(table.getTableViewForTesting().getItem(1).getLogcat(device2)).isEqualTo("")
    assertThat(table.getTableViewForTesting().getItem(2).getLogcat(device2)).isEqualTo("logcatD")
    assertThat(table.getTableViewForTesting().getItem(3).getLogcat(device2)).isEqualTo("logcatE")
    assertThat(table.getTableViewForTesting().getItem(4).getLogcat(device2)).isEqualTo("")
    assertThat(table.getTableViewForTesting().getItem(5).getLogcat(device2)).isEqualTo("logcatF")
  }

  @Test
  fun addTestResultsWithLogcatFile() {
    val table =
      AndroidTestResultsTableView(
        mockListener,
        projectRule.project,
        mockModule,
        mockLogger,
        mockAndroidTestResultsUserPreferencesManager,
        mockTestResultsPsiElementProvider,
      )
    val device = device("deviceId1", "deviceName1")
    table.addDevice(device)

    val logcatFile =
      File.createTempFile("test-logcat", ".txt").apply {
        deleteOnExit()
        writeText("file logcat content")
      }

    table.addTestCase(device, AndroidTestCase("testid1", "method1", "class1", "package1", logcatFile = logcatFile))

    val row = table.getTableViewForTesting().getItem(2)
    assertThat(row.getLogcat(device)).isEqualTo("file logcat content")
    assertThat(row.getLogcatFile(device)).isEqualTo(logcatFile)
  }

  @Test
  fun addTestResultsWithBenchmark() {
    val table =
      AndroidTestResultsTableView(
        mockListener,
        projectRule.project,
        mockModule,
        mockLogger,
        mockAndroidTestResultsUserPreferencesManager,
        mockTestResultsPsiElementProvider,
      )
    val device1 = device("deviceId1", "deviceName1")
    val device2 = device("deviceId2", "deviceName2")
    table.addDevice(device1)
    table.addDevice(device2)
    table.addTestCase(device1, AndroidTestCase("testid1", "method1", "class1", "package1", benchmark = "benchmarkA"))
    table.addTestCase(device1, AndroidTestCase("testid2", "method2", "class1", "package1", benchmark = "benchmarkB"))
    table.addTestCase(device1, AndroidTestCase("testid3", "method1", "class2", "package1", benchmark = "benchmarkC"))
    table.addTestCase(device2, AndroidTestCase("testid1", "method1", "class1", "package1", benchmark = "benchmarkD"))
    table.addTestCase(device2, AndroidTestCase("testid2", "method2", "class1", "package1", benchmark = "benchmarkE"))
    table.addTestCase(device2, AndroidTestCase("testid3", "method1", "class2", "package1", benchmark = "benchmarkF"))

    assertThat(table.getTableViewForTesting().getItem(0).getBenchmark(device1).lines.joinToString { it.rawText })
      .isEqualTo("benchmarkA, benchmarkB, benchmarkC")
    assertThat(table.getTableViewForTesting().getItem(1).getBenchmark(device1).lines.joinToString { it.rawText })
      .isEqualTo("benchmarkA, benchmarkB")
    assertThat(table.getTableViewForTesting().getItem(2).getBenchmark(device1).lines.joinToString { it.rawText }).isEqualTo("benchmarkA")
    assertThat(table.getTableViewForTesting().getItem(3).getBenchmark(device1).lines.joinToString { it.rawText }).isEqualTo("benchmarkB")
    assertThat(table.getTableViewForTesting().getItem(4).getBenchmark(device1).lines.joinToString { it.rawText }).isEqualTo("benchmarkC")
    assertThat(table.getTableViewForTesting().getItem(5).getBenchmark(device1).lines.joinToString { it.rawText }).isEqualTo("benchmarkC")

    assertThat(table.getTableViewForTesting().getItem(0).getBenchmark(device2).lines.joinToString { it.rawText })
      .isEqualTo("benchmarkD, benchmarkE, benchmarkF")
    assertThat(table.getTableViewForTesting().getItem(1).getBenchmark(device2).lines.joinToString { it.rawText })
      .isEqualTo("benchmarkD, benchmarkE")
    assertThat(table.getTableViewForTesting().getItem(2).getBenchmark(device2).lines.joinToString { it.rawText }).isEqualTo("benchmarkD")
    assertThat(table.getTableViewForTesting().getItem(3).getBenchmark(device2).lines.joinToString { it.rawText }).isEqualTo("benchmarkE")
    assertThat(table.getTableViewForTesting().getItem(4).getBenchmark(device2).lines.joinToString { it.rawText }).isEqualTo("benchmarkF")
    assertThat(table.getTableViewForTesting().getItem(5).getBenchmark(device2).lines.joinToString { it.rawText }).isEqualTo("benchmarkF")
  }

  @Test
  fun addTestResultsWithRetention() {
    val table =
      AndroidTestResultsTableView(
        mockListener,
        projectRule.project,
        mockModule,
        mockLogger,
        mockAndroidTestResultsUserPreferencesManager,
        mockTestResultsPsiElementProvider,
      )
    val device1 = device("deviceId1", "deviceName1")
    val retentionFilePath = "foo"
    val testcase1OnDevice1 =
      AndroidTestCase(
        id = "testid1",
        methodName = "method1",
        className = "class1",
        packageName = "package1",
        result = AndroidTestCaseResult.FAILED,
        retentionSnapshot = File(retentionFilePath),
      )

    table.addDevice(device1)
    table.addTestCase(device1, testcase1OnDevice1)

    assertThat(table.getTableViewForTesting().getItem(2).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.FAILED)
    assertThat(table.getTableViewForTesting().getItem(2).getRetentionSnapshot(device1)!!.path).isEqualTo(retentionFilePath)
  }

  @Test
  fun addTestResultsWithDuration() {
    val table =
      AndroidTestResultsTableView(
        mockListener,
        projectRule.project,
        mockModule,
        mockLogger,
        mockAndroidTestResultsUserPreferencesManager,
        mockTestResultsPsiElementProvider,
      )
    val device1 = device("deviceId1", "deviceName1")
    val device2 = device("deviceId2", "deviceName2")
    table.addDevice(device1)
    table.addDevice(device2)
    table.addTestCase(
      device1,
      AndroidTestCase("testid1", "method1", "class1", "package1", startTimestampMillis = 0, endTimestampMillis = 100),
    )
    table.addTestCase(
      device1,
      AndroidTestCase("testid2", "method2", "class1", "package1", startTimestampMillis = 0, endTimestampMillis = 200),
    )
    table.addTestCase(
      device1,
      AndroidTestCase("testid3", "method1", "class2", "package1", startTimestampMillis = 0, endTimestampMillis = 300),
    )
    table.addTestCase(
      device2,
      AndroidTestCase("testid1", "method1", "class1", "package1", startTimestampMillis = 0, endTimestampMillis = 400),
    )
    table.addTestCase(
      device2,
      AndroidTestCase("testid2", "method2", "class1", "package1", startTimestampMillis = 0, endTimestampMillis = 500),
    )
    table.addTestCase(
      device2,
      AndroidTestCase("testid3", "method1", "class2", "package1", startTimestampMillis = 0, endTimestampMillis = 600),
    )

    assertThat(table.getTableViewForTesting().getItem(0).getDuration(device1)).isEqualTo(Duration.ofMillis(100 + 200 + 300))
    assertThat(table.getTableViewForTesting().getItem(1).getDuration(device1)).isEqualTo(Duration.ofMillis(100 + 200))
    assertThat(table.getTableViewForTesting().getItem(2).getDuration(device1)).isEqualTo(Duration.ofMillis(100))
    assertThat(table.getTableViewForTesting().getItem(3).getDuration(device1)).isEqualTo(Duration.ofMillis(200))
    assertThat(table.getTableViewForTesting().getItem(4).getDuration(device1)).isEqualTo(Duration.ofMillis(300))
    assertThat(table.getTableViewForTesting().getItem(5).getDuration(device1)).isEqualTo(Duration.ofMillis(300))

    assertThat(table.getTableViewForTesting().getItem(0).getDuration(device2)).isEqualTo(Duration.ofMillis(400 + 500 + 600))
    assertThat(table.getTableViewForTesting().getItem(1).getDuration(device2)).isEqualTo(Duration.ofMillis(400 + 500))
    assertThat(table.getTableViewForTesting().getItem(2).getDuration(device2)).isEqualTo(Duration.ofMillis(400))
    assertThat(table.getTableViewForTesting().getItem(3).getDuration(device2)).isEqualTo(Duration.ofMillis(500))
    assertThat(table.getTableViewForTesting().getItem(4).getDuration(device2)).isEqualTo(Duration.ofMillis(600))
    assertThat(table.getTableViewForTesting().getItem(5).getDuration(device2)).isEqualTo(Duration.ofMillis(600))
  }

  @Test
  fun addTestResultsWithNoClass() {
    val table =
      AndroidTestResultsTableView(
        mockListener,
        projectRule.project,
        mockModule,
        mockLogger,
        mockAndroidTestResultsUserPreferencesManager,
        mockTestResultsPsiElementProvider,
      )
    val device1 = device("deviceId1", "deviceName1")
    val device2 = device("deviceId2", "deviceName2")
    val testcase1OnDevice1 = AndroidTestCase("testid1", "method1", "", "")
    val testcase2OnDevice1 = AndroidTestCase("testid2", "method2", "", "")
    val testcase1OnDevice2 = AndroidTestCase("testid1", "method1", "", "")

    table.addDevice(device1)
    table.addDevice(device2)
    table.addTestCase(device1, testcase1OnDevice1)
    table.addTestCase(device1, testcase2OnDevice1)
    table.addTestCase(device2, testcase1OnDevice2)

    // No test cases are finished yet.
    assertThat(table.getTableViewForTesting().rowCount).isEqualTo(3)
    assertThat(table.getTableViewForTesting().getItem(0).getFullTestCaseName()).isEqualTo("")
    assertThat(table.getTableViewForTesting().getItem(0).getTestResultSummary()).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(0).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(0).getTestCaseResult(device2)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(1).getFullTestCaseName()).isEqualTo("method1")
    assertThat(table.getTableViewForTesting().getItem(1).getTestResultSummary()).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(1).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(1).getTestCaseResult(device2)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(2).getFullTestCaseName()).isEqualTo("method2")
    assertThat(table.getTableViewForTesting().getItem(2).getTestResultSummary()).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(2).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(2).getTestCaseResult(device2)).isNull()

    // Let test case 1 and 2 finish on the device 1.
    testcase1OnDevice1.result = AndroidTestCaseResult.PASSED
    testcase2OnDevice1.result = AndroidTestCaseResult.FAILED

    assertThat(table.getTableViewForTesting().getItem(0).getTestResultSummary()).isEqualTo(AndroidTestCaseResult.FAILED)
    assertThat(table.getTableViewForTesting().getItem(0).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.FAILED)
    assertThat(table.getTableViewForTesting().getItem(0).getTestCaseResult(device2)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(1).getTestResultSummary()).isEqualTo(AndroidTestCaseResult.PASSED)
    assertThat(table.getTableViewForTesting().getItem(1).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.PASSED)
    assertThat(table.getTableViewForTesting().getItem(1).getTestCaseResult(device2)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(2).getTestResultSummary()).isEqualTo(AndroidTestCaseResult.FAILED)
    assertThat(table.getTableViewForTesting().getItem(2).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.FAILED)
    assertThat(table.getTableViewForTesting().getItem(2).getTestCaseResult(device2)).isNull()

    // Let test case 1 finish on the device 2.
    testcase1OnDevice2.result = AndroidTestCaseResult.PASSED

    assertThat(table.getTableViewForTesting().getItem(0).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.FAILED)
    assertThat(table.getTableViewForTesting().getItem(1).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.PASSED)
    assertThat(table.getTableViewForTesting().getItem(1).getTestCaseResult(device2)).isEqualTo(AndroidTestCaseResult.PASSED)
  }

  @Test
  fun addTestResultsWithTestSteps() {
    val table =
      AndroidTestResultsTableView(
        mockListener,
        projectRule.project,
        mockModule,
        mockLogger,
        mockAndroidTestResultsUserPreferencesManager,
        mockTestResultsPsiElementProvider,
      )
    val device1 = device("deviceId1", "deviceName1")
    val device2 = device("deviceId2", "deviceName2")
    val testCase1OnDevice1 = AndroidTestCase("testid1", "method1", "class1", "package1")
    val testCase2OnDevice1 = AndroidTestCase("testid2", "method2", "class2", "package2")
    val testCase1OnDevice2 = AndroidTestCase("testid1", "method1", "class1", "package1")

    val testCase1Step1OnDevice1 = AndroidTestStep("case1.step1", 0, "step1")
    val testCase1Step2OnDevice1 = AndroidTestStep("case1.step2", 1, "step2")
    val testCase2Step1OnDevice1 = AndroidTestStep("case2.step1", 2, "step1")
    val testCase1Step1OnDevice2 = AndroidTestStep("case1.step1", 0, "step1")

    table.addDevice(device1)
    table.addDevice(device2)

    table.addTestCase(device1, testCase1OnDevice1)
    table.addTestStep(device1, testCase1OnDevice1, testCase1Step1OnDevice1)
    table.addTestStep(device1, testCase1OnDevice1, testCase1Step2OnDevice1)

    table.addTestCase(device1, testCase2OnDevice1)
    table.addTestStep(device1, testCase2OnDevice1, testCase2Step1OnDevice1)

    table.addTestCase(device2, testCase1OnDevice2)
    table.addTestStep(device2, testCase1OnDevice2, testCase1Step1OnDevice2)

    // No test cases are finished yet.
    assertThat(table.getTableViewForTesting().rowCount).isEqualTo(8)
    assertThat(table.getTableViewForTesting().getItem(0).getFullTestCaseName()).isEqualTo("")
    assertThat(table.getTableViewForTesting().getItem(0).getTestResultSummary()).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(0).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(0).getTestCaseResult(device2)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(1).getFullTestCaseName()).isEqualTo("package1.class1.")
    assertThat(table.getTableViewForTesting().getItem(1).getTestResultSummary()).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(1).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(1).getTestCaseResult(device2)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(2).getFullTestCaseName()).isEqualTo("package1.class1.method1")
    assertThat(table.getTableViewForTesting().getItem(2).getTestResultSummary()).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(2).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(2).getTestCaseResult(device2)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(3).getFullTestCaseName()).isEqualTo("step1")
    assertThat(table.getTableViewForTesting().getItem(3).getTestResultSummary()).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(3).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(3).getTestCaseResult(device2)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(4).getFullTestCaseName()).isEqualTo("step2")
    assertThat(table.getTableViewForTesting().getItem(4).getTestResultSummary()).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(4).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(4).getTestCaseResult(device2)).isNull()
    assertThat(table.getTableViewForTesting().getItem(5).getFullTestCaseName()).isEqualTo("package2.class2.")
    assertThat(table.getTableViewForTesting().getItem(5).getTestResultSummary()).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(5).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(5).getTestCaseResult(device2)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(6).getFullTestCaseName()).isEqualTo("package2.class2.method2")
    assertThat(table.getTableViewForTesting().getItem(6).getTestResultSummary()).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(6).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(6).getTestCaseResult(device2)).isNull()
    assertThat(table.getTableViewForTesting().getItem(7).getFullTestCaseName()).isEqualTo("step1")
    assertThat(table.getTableViewForTesting().getItem(7).getTestResultSummary()).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(7).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(7).getTestCaseResult(device2)).isNull()

    // Let test case 1 and 2 finish on the device 1.
    testCase1Step1OnDevice1.result = AndroidTestCaseResult.PASSED
    testCase1Step2OnDevice1.result = AndroidTestCaseResult.PASSED
    testCase1OnDevice1.result = AndroidTestCaseResult.PASSED

    testCase2Step1OnDevice1.result = AndroidTestCaseResult.FAILED
    testCase2OnDevice1.result = AndroidTestCaseResult.FAILED

    assertThat(table.getTableViewForTesting().rowCount).isEqualTo(8)
    assertThat(table.getTableViewForTesting().getItem(0).getTestResultSummary()).isEqualTo(AndroidTestCaseResult.FAILED)
    assertThat(table.getTableViewForTesting().getItem(0).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.FAILED)
    assertThat(table.getTableViewForTesting().getItem(0).getTestCaseResult(device2)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(1).getTestResultSummary()).isEqualTo(AndroidTestCaseResult.PASSED)
    assertThat(table.getTableViewForTesting().getItem(1).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.PASSED)
    assertThat(table.getTableViewForTesting().getItem(1).getTestCaseResult(device2)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(2).getFullTestCaseName()).isEqualTo("package1.class1.method1")
    assertThat(table.getTableViewForTesting().getItem(2).getTestResultSummary()).isEqualTo(AndroidTestCaseResult.PASSED)
    assertThat(table.getTableViewForTesting().getItem(2).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.PASSED)
    assertThat(table.getTableViewForTesting().getItem(2).getTestCaseResult(device2)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(3).getFullTestCaseName()).isEqualTo("step1")
    assertThat(table.getTableViewForTesting().getItem(3).getTestResultSummary()).isEqualTo(AndroidTestCaseResult.PASSED)
    assertThat(table.getTableViewForTesting().getItem(3).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.PASSED)
    assertThat(table.getTableViewForTesting().getItem(3).getTestCaseResult(device2)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(4).getFullTestCaseName()).isEqualTo("step2")
    assertThat(table.getTableViewForTesting().getItem(4).getTestResultSummary()).isEqualTo(AndroidTestCaseResult.PASSED)
    assertThat(table.getTableViewForTesting().getItem(4).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.PASSED)
    assertThat(table.getTableViewForTesting().getItem(4).getTestCaseResult(device2)).isNull()
    assertThat(table.getTableViewForTesting().getItem(5).getFullTestCaseName()).isEqualTo("package2.class2.")
    assertThat(table.getTableViewForTesting().getItem(5).getTestResultSummary()).isEqualTo(AndroidTestCaseResult.FAILED)
    assertThat(table.getTableViewForTesting().getItem(5).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.FAILED)
    assertThat(table.getTableViewForTesting().getItem(5).getTestCaseResult(device2)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(6).getFullTestCaseName()).isEqualTo("package2.class2.method2")
    assertThat(table.getTableViewForTesting().getItem(6).getTestResultSummary()).isEqualTo(AndroidTestCaseResult.FAILED)
    assertThat(table.getTableViewForTesting().getItem(6).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.FAILED)
    assertThat(table.getTableViewForTesting().getItem(6).getTestCaseResult(device2)).isNull()
    assertThat(table.getTableViewForTesting().getItem(7).getFullTestCaseName()).isEqualTo("step1")
    assertThat(table.getTableViewForTesting().getItem(7).getTestResultSummary()).isEqualTo(AndroidTestCaseResult.FAILED)
    assertThat(table.getTableViewForTesting().getItem(7).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.FAILED)
    assertThat(table.getTableViewForTesting().getItem(7).getTestCaseResult(device2)).isNull()

    // Let test case 1 finish on the device 2.
    testCase1Step1OnDevice2.result = AndroidTestCaseResult.PASSED
    testCase1OnDevice2.result = AndroidTestCaseResult.PASSED

    assertThat(table.getTableViewForTesting().getItem(0).getTestCaseResult(device2)).isEqualTo(AndroidTestCaseResult.PASSED)
    assertThat(table.getTableViewForTesting().getItem(2).getTestCaseResult(device2)).isEqualTo(AndroidTestCaseResult.PASSED)
    assertThat(table.getTableViewForTesting().getItem(2).getTestCaseResult(device2)).isEqualTo(AndroidTestCaseResult.PASSED)
    assertThat(table.getTableViewForTesting().getItem(3).getTestCaseResult(device2)).isEqualTo(AndroidTestCaseResult.PASSED)
  }

  @Test
  fun clickTestResultsRow() {
    val table =
      AndroidTestResultsTableView(
        mockListener,
        projectRule.project,
        mockModule,
        mockLogger,
        mockAndroidTestResultsUserPreferencesManager,
        mockTestResultsPsiElementProvider,
      )
    val device1 = device("deviceId1", "deviceName1")
    val device2 = device("deviceId2", "deviceName2")

    table.addDevice(device1)
    table.addDevice(device2)
    table.addTestCase(device1, AndroidTestCase("testid1", "method1", "class1", "package1"))
    table.addTestCase(device1, AndroidTestCase("testid2", "method2", "class2", "package2"))
    table.addTestCase(device2, AndroidTestCase("testid1", "method1", "class1", "package1"))
    table.addTestCase(device2, AndroidTestCase("testid2", "method2", "class2", "package2"))

    // Select the test case 1. Click on the test name column.
    table.getTableViewForTesting().setColumnSelectionInterval(0, 0)
    table.getTableViewForTesting().selectionModel.setSelectionInterval(2, 2)

    verify(mockListener).onAndroidTestResultsRowSelected(argThat { it.methodName == "method1" }, isNull())

    // Select the test case 1. Click on the device 2 column.
    table.getTableViewForTesting().setColumnSelectionInterval(4, 4)

    verify(mockListener).onAndroidTestResultsRowSelected(argThat { it.methodName == "method1" }, eq(device2))

    // Select the test case 2. Click on the device2 column.
    table.getTableViewForTesting().selectionModel.setSelectionInterval(4, 4)

    verify(mockListener).onAndroidTestResultsRowSelected(argThat { it.methodName == "method2" }, eq(device2))

    // Selecting the test case 2 again after clearing the selection should trigger the callback.
    // (Because a user may click the same row again after he/she closes the second page.)
    table.clearSelection()
    table.getTableViewForTesting().setColumnSelectionInterval(4, 4)
    table.getTableViewForTesting().selectionModel.setSelectionInterval(4, 4)

    verify(mockListener, times(2)).onAndroidTestResultsRowSelected(argThat { it.methodName == "method2" }, eq(device2))
  }

  @Test
  fun editCellAtShouldNotCrashWithFilterApplied() {
    val table =
      AndroidTestResultsTableView(
        mockListener,
        projectRule.project,
        mockModule,
        mockLogger,
        mockAndroidTestResultsUserPreferencesManager,
        mockTestResultsPsiElementProvider,
      )
    val device1 = device("deviceId1", "deviceName1")
    val device2 = device("deviceId2", "deviceName2")

    table.addDevice(device1)
    table.addDevice(device2)
    table.addTestCase(device1, AndroidTestCase("testid1", "method1", "class1", "package1", AndroidTestCaseResult.PASSED))
    table.addTestCase(device1, AndroidTestCase("testid2", "method2", "class2", "package2", AndroidTestCaseResult.FAILED))
    table.addTestCase(device2, AndroidTestCase("testid1", "method1", "class1", "package1", AndroidTestCaseResult.PASSED))
    table.addTestCase(device2, AndroidTestCase("testid2", "method2", "class2", "package2", AndroidTestCaseResult.FAILED))

    table.setColumnFilter { it.deviceName == "deviceName2" }
    table.setRowFilter { it.getTestResultSummary() == AndroidTestCaseResult.FAILED }

    assertThat(table.getTableViewForTesting().editCellAt(2, 2)).isFalse()
  }

  @Test
  fun setRowFilter() {
    val table =
      AndroidTestResultsTableView(
        mockListener,
        projectRule.project,
        mockModule,
        mockLogger,
        mockAndroidTestResultsUserPreferencesManager,
        mockTestResultsPsiElementProvider,
      )
    val device = device("deviceId", "deviceName")
    val testcase1 = AndroidTestCase("testid1", "method1", "class1", "package1")
    val testcase2 = AndroidTestCase("testid2", "method2", "class2", "package2")

    table.addDevice(device)
    table.addTestCase(device, testcase1)
    table.addTestCase(device, testcase2)
    table.setRowFilter { results -> results.methodName == "method2" }

    val view = table.getTableViewForTesting()
    assertThat(view.rowCount).isEqualTo(3)
    assertThat(view.getItem(0).getFullTestCaseName()).isEqualTo("")
    assertThat(view.getItem(1).getFullTestCaseName()).isEqualTo("package2.class2.")
    assertThat(view.getItem(2).getFullTestCaseName()).isEqualTo("package2.class2.method2")
  }

  @Test
  fun filteringWorksForTestSteps() {
    val table =
      AndroidTestResultsTableView(
        mockListener,
        projectRule.project,
        mockModule,
        mockLogger,
        mockAndroidTestResultsUserPreferencesManager,
        mockTestResultsPsiElementProvider,
      )
    val device = device("deviceId", "deviceName")
    val testcase1 = AndroidTestCase("testid1", "method1", "class1", "package1", result = AndroidTestCaseResult.FAILED)
    val testcase1step1 = AndroidTestStep("testid1.step1", 0, "case1 step1", result = AndroidTestCaseResult.PASSED)
    val testcase1step2 = AndroidTestStep("testid1.step2", 1, "case1 step2", result = AndroidTestCaseResult.FAILED)
    val testcase2 = AndroidTestCase("testid2", "method2", "class2", "package2", result = AndroidTestCaseResult.SKIPPED)
    val testcase2step1 = AndroidTestStep("testid2.step1", 0, "case2 step1", result = AndroidTestCaseResult.SKIPPED)

    table.addDevice(device)
    table.addTestCase(device, testcase1)
    table.addTestStep(device, testcase1, testcase1step1)
    table.addTestStep(device, testcase1, testcase1step2)
    table.addTestCase(device, testcase2)
    table.addTestStep(device, testcase2, testcase2step1)

    // Apply filter
    table.setRowFilter { results -> results.getTestResultSummary() == AndroidTestCaseResult.FAILED }

    // Verify that the only the FAILED test is shown
    var view = table.getTableViewForTesting()
    assertThat(view.rowCount).isEqualTo(4)
    assertThat(view.getItem(0).getFullTestCaseName()).isEqualTo("")
    assertThat(view.getItem(1).getFullTestCaseName()).isEqualTo("package1.class1.")
    assertThat(view.getItem(2).getFullTestCaseName()).isEqualTo("package1.class1.method1")
    assertThat(view.getItem(3).getFullTestCaseName()).isEqualTo("case1 step2")

    // Remove filter
    table.setRowFilter { _ -> true }
    table.expandAllRows()

    // Verify that all the tests are shown again
    view = table.getTableViewForTesting()
    assertThat(view.rowCount).isEqualTo(8)
    assertThat(view.getItem(0).getFullTestCaseName()).isEqualTo("")
    assertThat(view.getItem(1).getFullTestCaseName()).isEqualTo("package1.class1.")
    assertThat(view.getItem(2).getFullTestCaseName()).isEqualTo("package1.class1.method1")
    assertThat(view.getItem(3).getFullTestCaseName()).isEqualTo("case1 step1")
    assertThat(view.getItem(4).getFullTestCaseName()).isEqualTo("case1 step2")
    assertThat(view.getItem(5).getFullTestCaseName()).isEqualTo("package2.class2.")
    assertThat(view.getItem(6).getFullTestCaseName()).isEqualTo("package2.class2.method2")
    assertThat(view.getItem(7).getFullTestCaseName()).isEqualTo("case2 step1")
  }

  @Test
  fun setColumnFilter() {
    val table =
      AndroidTestResultsTableView(
        mockListener,
        projectRule.project,
        mockModule,
        mockLogger,
        mockAndroidTestResultsUserPreferencesManager,
        mockTestResultsPsiElementProvider,
      )
    val device1 = device("deviceId1", "deviceName1")
    val device2 = device("deviceId2", "deviceName2")
    val device3 = device("deviceId3", "deviceName3")

    table.addDevice(device1)
    table.addDevice(device2)
    table.addDevice(device3)

    val view = table.getTableViewForTesting()
    val model = table.getModelForTesting()

    assertThat(view.columnCount).isEqualTo(6)
    assertThat(model.columns[0].name).isEqualTo("Tests")
    assertThat(model.columns[1].name).isEqualTo("Duration")
    assertThat(model.columns[2].name).isEqualTo("Status")
    assertThat(model.columns[3].name).isEqualTo("deviceName1")
    assertThat(model.columns[4].name).isEqualTo("deviceName2")
    assertThat(model.columns[5].name).isEqualTo("deviceName3")

    // Apply column filter.
    table.setColumnFilter { device -> device.id == "deviceId2" }

    // Status column is not displayed because only a single device is selected.
    assertThat(view.columnCount).isEqualTo(3)
    assertThat(model.columns[0].name).isEqualTo("Tests")
    assertThat(model.columns[1].name).isEqualTo("Duration")
    assertThat(model.columns[2].name).isEqualTo("deviceName2")

    // Apply column filter.
    table.setColumnFilter { device -> device.id == "deviceId1" || device.id == "deviceId2" }

    // Status column is displayed because multiple devices are selected.
    assertThat(view.columnCount).isEqualTo(5)
    assertThat(model.columns[0].name).isEqualTo("Tests")
    assertThat(model.columns[1].name).isEqualTo("Duration")
    assertThat(model.columns[2].name).isEqualTo("Status")
    assertThat(model.columns[3].name).isEqualTo("deviceName1")
    assertThat(model.columns[4].name).isEqualTo("deviceName2")

    // Apply column filter.
    table.setColumnFilter { device -> false }

    // Status column is not displayed when zero devices are selected.
    assertThat(view.columnCount).isEqualTo(2)
    assertThat(model.columns[0].name).isEqualTo("Tests")
    assertThat(model.columns[1].name).isEqualTo("Duration")
  }

  @Test
  fun setColumnFilterWithSortColumnSelected() {
    val table =
      AndroidTestResultsTableView(
        mockListener,
        projectRule.project,
        mockModule,
        mockLogger,
        mockAndroidTestResultsUserPreferencesManager,
        mockTestResultsPsiElementProvider,
      )
    val device1 = device("deviceId1", "deviceName1")
    val device2 = device("deviceId2", "deviceName2")
    val device3 = device("deviceId3", "deviceName3")

    table.addDevice(device1)
    table.addDevice(device2)
    table.addDevice(device3)

    val view = table.getTableViewForTesting()
    val model = table.getModelForTesting()
    val columnModel = view.tableHeader.columnModel

    assertThat(view.columnCount).isEqualTo(6)
    assertThat(model.columns[0].name).isEqualTo("Tests")
    assertThat(model.columns[1].name).isEqualTo("Duration")
    assertThat(model.columns[2].name).isEqualTo("Status")
    assertThat(model.columns[3].name).isEqualTo("deviceName1")
    assertThat(model.columns[4].name).isEqualTo("deviceName2")
    assertThat(model.columns[5].name).isEqualTo("deviceName3")

    // Click on the device1 table header to sort them by device1 results in ascending order.
    var deviceStatusColumnPositionX =
      columnModel.getColumn(0).width + columnModel.getColumn(1).width + columnModel.getColumn(2).width + columnModel.getColumn(2).width + 1
    view.tableHeader.mouseListeners.forEach {
      it.mouseClicked(MouseEvent(view.tableHeader, 0, 0, 0, deviceStatusColumnPositionX, 0, /* clickCount= */ 1, false))
    }

    // Apply column filter to filter by device 2, which removes the current sort column.
    table.setColumnFilter { device -> device.id == "deviceId2" }

    // Device2 is displayed.
    assertThat(view.columnCount).isEqualTo(3)
    assertThat(model.columns[0].name).isEqualTo("Tests")
    assertThat(model.columns[1].name).isEqualTo("Duration")
    assertThat(model.columns[2].name).isEqualTo("deviceName2")

    // Click on the device2 table header to sort them by device2 in ascending order.
    deviceStatusColumnPositionX = columnModel.getColumn(0).width + columnModel.getColumn(1).width + columnModel.getColumn(2).width + 1
    view.tableHeader.mouseListeners.forEach {
      it.mouseClicked(MouseEvent(view.tableHeader, 0, 0, 0, deviceStatusColumnPositionX, 0, /* clickCount= */ 1, false))
    }

    // Apply column filter to show all devices.
    table.setColumnFilter { true }

    // All columns are displayed
    assertThat(view.columnCount).isEqualTo(6)
    assertThat(model.columns[0].name).isEqualTo("Tests")
    assertThat(model.columns[1].name).isEqualTo("Duration")
    assertThat(model.columns[2].name).isEqualTo("Status")
    assertThat(model.columns[3].name).isEqualTo("deviceName1")
    assertThat(model.columns[4].name).isEqualTo("deviceName2")
    assertThat(model.columns[5].name).isEqualTo("deviceName3")
  }

  @Test
  fun startTime() {
    val table =
      AndroidTestResultsTableView(
        mockListener,
        projectRule.project,
        mockModule,
        mockLogger,
        mockAndroidTestResultsUserPreferencesManager,
        mockTestResultsPsiElementProvider,
      )
    val device1 = device("deviceId1", "deviceName1")

    val startTime0 = 100L
    val startTime1 = 101L
    val startTime2 = 102L
    table.addDevice(device1)
    table.addTestCase(
      device1,
      AndroidTestCase(
        "testid3",
        "method1",
        "class2",
        "package1",
        startTimestampMillis = startTime0,
        endTimestampMillis = 400,
        result = AndroidTestCaseResult.FAILED,
      ),
    )
    table.addTestCase(
      device1,
      AndroidTestCase(
        "testid1",
        "method1",
        "class1",
        "package1",
        startTimestampMillis = startTime1,
        endTimestampMillis = 200,
        result = AndroidTestCaseResult.SKIPPED,
      ),
    )
    table.addTestCase(
      device1,
      AndroidTestCase(
        "testid2",
        "method2",
        "class1",
        "package1",
        startTimestampMillis = startTime2,
        endTimestampMillis = 100,
        result = AndroidTestCaseResult.PASSED,
      ),
    )

    assertThat((table.getModelForTesting().root as AndroidTestResults).getStartTime(device1)).isEqualTo(startTime0)
  }

  @Test
  fun startTimeWithNull() {
    val table =
      AndroidTestResultsTableView(
        mockListener,
        projectRule.project,
        mockModule,
        mockLogger,
        mockAndroidTestResultsUserPreferencesManager,
        mockTestResultsPsiElementProvider,
      )
    val device1 = device("deviceId1", "deviceName1")

    val startTime0 = 100L
    val startTime1: Long? = null
    table.addDevice(device1)
    table.addTestCase(
      device1,
      AndroidTestCase(
        "testid3",
        "method1",
        "class2",
        "package1",
        startTimestampMillis = startTime0,
        endTimestampMillis = 400,
        result = AndroidTestCaseResult.FAILED,
      ),
    )
    table.addTestCase(
      device1,
      AndroidTestCase(
        "testid1",
        "method1",
        "class1",
        "package1",
        startTimestampMillis = startTime1,
        endTimestampMillis = 200,
        result = AndroidTestCaseResult.SKIPPED,
      ),
    )

    assertThat((table.getModelForTesting().root as AndroidTestResults).getStartTime(device1)).isEqualTo(startTime0)
  }

  @Test
  fun startTimeAllNull() {
    val table =
      AndroidTestResultsTableView(
        mockListener,
        projectRule.project,
        mockModule,
        mockLogger,
        mockAndroidTestResultsUserPreferencesManager,
        mockTestResultsPsiElementProvider,
      )
    val device1 = device("deviceId1", "deviceName1")

    val startTime0: Long? = null
    val startTime1: Long? = null
    table.addDevice(device1)
    table.addTestCase(
      device1,
      AndroidTestCase(
        "testid3",
        "method1",
        "class2",
        "package1",
        startTimestampMillis = startTime0,
        endTimestampMillis = 400,
        result = AndroidTestCaseResult.FAILED,
      ),
    )
    table.addTestCase(
      device1,
      AndroidTestCase(
        "testid1",
        "method1",
        "class1",
        "package1",
        startTimestampMillis = startTime1,
        endTimestampMillis = 200,
        result = AndroidTestCaseResult.SKIPPED,
      ),
    )

    assertThat((table.getModelForTesting().root as AndroidTestResults).getStartTime(device1)).isNull()
  }

  @Test
  fun sortRows() {
    val table =
      AndroidTestResultsTableView(
        mockListener,
        projectRule.project,
        mockModule,
        mockLogger,
        mockAndroidTestResultsUserPreferencesManager,
        mockTestResultsPsiElementProvider,
      )
    val device1 = device("deviceId1", "deviceName1")

    table.addDevice(device1)
    table.addTestCase(
      device1,
      AndroidTestCase(
        "testid3",
        "method1",
        "class2",
        "package1",
        startTimestampMillis = 0,
        endTimestampMillis = 400,
        result = AndroidTestCaseResult.FAILED,
      ),
    )
    table.addTestCase(
      device1,
      AndroidTestCase(
        "testid1",
        "method1",
        "class1",
        "package1",
        startTimestampMillis = 0,
        endTimestampMillis = 200,
        result = AndroidTestCaseResult.SKIPPED,
      ),
    )
    table.addTestCase(
      device1,
      AndroidTestCase(
        "testid2",
        "method2",
        "class1",
        "package1",
        startTimestampMillis = 0,
        endTimestampMillis = 100,
        result = AndroidTestCaseResult.PASSED,
      ),
    )

    val view = table.getTableViewForTesting()
    assertThat(view.rowCount).isEqualTo(6)

    // Click on test name table header to sort them by name in ascending order.
    view.tableHeader.mouseListeners.forEach { it.mouseClicked(MouseEvent(view.tableHeader, 0, 0, 0, 0, 0, /* clickCount= */ 1, false)) }

    assertThat(table.getTableViewForTesting().getItem(0).getFullTestCaseName()).isEqualTo("")
    assertThat(table.getTableViewForTesting().getItem(1).getFullTestCaseName()).isEqualTo("package1.class1.")
    assertThat(table.getTableViewForTesting().getItem(2).getFullTestCaseName()).isEqualTo("package1.class1.method1")
    assertThat(table.getTableViewForTesting().getItem(3).getFullTestCaseName()).isEqualTo("package1.class1.method2")
    assertThat(table.getTableViewForTesting().getItem(4).getFullTestCaseName()).isEqualTo("package1.class2.")
    assertThat(table.getTableViewForTesting().getItem(5).getFullTestCaseName()).isEqualTo("package1.class2.method1")

    // Click on test name table header again to sort them by name in descending order.
    view.tableHeader.mouseListeners.forEach { it.mouseClicked(MouseEvent(view.tableHeader, 0, 0, 0, 0, 0, /* clickCount= */ 1, false)) }

    assertThat(table.getTableViewForTesting().getItem(0).getFullTestCaseName()).isEqualTo("")
    assertThat(table.getTableViewForTesting().getItem(1).getFullTestCaseName()).isEqualTo("package1.class2.")
    assertThat(table.getTableViewForTesting().getItem(2).getFullTestCaseName()).isEqualTo("package1.class2.method1")
    assertThat(table.getTableViewForTesting().getItem(3).getFullTestCaseName()).isEqualTo("package1.class1.")
    assertThat(table.getTableViewForTesting().getItem(4).getFullTestCaseName()).isEqualTo("package1.class1.method2")
    assertThat(table.getTableViewForTesting().getItem(5).getFullTestCaseName()).isEqualTo("package1.class1.method1")

    // Click on test name table header again to bring back the original insertion order.
    view.tableHeader.mouseListeners.forEach { it.mouseClicked(MouseEvent(view.tableHeader, 0, 0, 0, 0, 0, /* clickCount= */ 1, false)) }

    assertThat(table.getTableViewForTesting().getItem(0).getFullTestCaseName()).isEqualTo("")
    assertThat(table.getTableViewForTesting().getItem(1).getFullTestCaseName()).isEqualTo("package1.class2.")
    assertThat(table.getTableViewForTesting().getItem(2).getFullTestCaseName()).isEqualTo("package1.class2.method1")
    assertThat(table.getTableViewForTesting().getItem(3).getFullTestCaseName()).isEqualTo("package1.class1.")
    assertThat(table.getTableViewForTesting().getItem(4).getFullTestCaseName()).isEqualTo("package1.class1.method1")
    assertThat(table.getTableViewForTesting().getItem(5).getFullTestCaseName()).isEqualTo("package1.class1.method2")

    // Click on test duration table header to sort them by duration in ascending order.
    val durationColumnPositionX = view.tableHeader.columnModel.getColumn(0).width + 1
    view.tableHeader.mouseListeners.forEach {
      it.mouseClicked(MouseEvent(view.tableHeader, 0, 0, 0, durationColumnPositionX, 0, /* clickCount= */ 1, false))
    }

    assertThat(table.getTableViewForTesting().getItem(0).getFullTestCaseName()).isEqualTo("")
    assertThat(table.getTableViewForTesting().getItem(1).getFullTestCaseName()).isEqualTo("package1.class1.")
    assertThat(table.getTableViewForTesting().getItem(2).getFullTestCaseName()).isEqualTo("package1.class1.method2") // 100 ms
    assertThat(table.getTableViewForTesting().getItem(3).getFullTestCaseName()).isEqualTo("package1.class1.method1") // 200 ms
    assertThat(table.getTableViewForTesting().getItem(4).getFullTestCaseName()).isEqualTo("package1.class2.")
    assertThat(table.getTableViewForTesting().getItem(5).getFullTestCaseName()).isEqualTo("package1.class2.method1") // 400 ms

    // Click on test status table header to sort them by test status in ascending order.
    val columnModel = view.tableHeader.columnModel
    val statusColumnPositionX = columnModel.getColumn(0).width + columnModel.getColumn(1).width + 1
    view.tableHeader.mouseListeners.forEach {
      it.mouseClicked(MouseEvent(view.tableHeader, 0, 0, 0, statusColumnPositionX, 0, /* clickCount= */ 1, false))
    }

    assertThat(table.getTableViewForTesting().getItem(0).getFullTestCaseName()).isEqualTo("")
    assertThat(table.getTableViewForTesting().getItem(1).getFullTestCaseName()).isEqualTo("package1.class2.")
    assertThat(table.getTableViewForTesting().getItem(2).getFullTestCaseName()).isEqualTo("package1.class2.method1") // failed
    assertThat(table.getTableViewForTesting().getItem(3).getFullTestCaseName()).isEqualTo("package1.class1.")
    assertThat(table.getTableViewForTesting().getItem(4).getFullTestCaseName()).isEqualTo("package1.class1.method1") // skipped
    assertThat(table.getTableViewForTesting().getItem(5).getFullTestCaseName()).isEqualTo("package1.class1.method2") // passed

    // Click on a device test status table header to sort them by test status in ascending order.
    val deviceStatusColumnPositionX = columnModel.getColumn(0).width + columnModel.getColumn(1).width + columnModel.getColumn(2).width + 1
    view.tableHeader.mouseListeners.forEach {
      it.mouseClicked(MouseEvent(view.tableHeader, 0, 0, 0, deviceStatusColumnPositionX, 0, /* clickCount= */ 1, false))
    }

    assertThat(table.getTableViewForTesting().getItem(0).getFullTestCaseName()).isEqualTo("")
    assertThat(table.getTableViewForTesting().getItem(1).getFullTestCaseName()).isEqualTo("package1.class2.")
    assertThat(table.getTableViewForTesting().getItem(2).getFullTestCaseName()).isEqualTo("package1.class2.method1") // failed
    assertThat(table.getTableViewForTesting().getItem(3).getFullTestCaseName()).isEqualTo("package1.class1.")
    assertThat(table.getTableViewForTesting().getItem(4).getFullTestCaseName()).isEqualTo("package1.class1.method1") // skipped
    assertThat(table.getTableViewForTesting().getItem(5).getFullTestCaseName()).isEqualTo("package1.class1.method2") // passed
  }

  @Test
  fun tableShouldUpdateColumnsWidthsAfterResize() {
    whenever(mockAndroidTestRunConfiguration.project).thenReturn(projectRule.project)
    val androidTestResultsUserPreferencesManager =
      AndroidTestResultsUserPreferencesManager(mockAndroidTestRunConfiguration, hashSetOf("deviceId1"))
    val table =
      AndroidTestResultsTableView(
        mockListener,
        projectRule.project,
        mockModule,
        mockLogger,
        androidTestResultsUserPreferencesManager,
        mockTestResultsPsiElementProvider,
      )
    val device1 = device("deviceId1", "deviceName1")
    table.addDevice(device1)
    table.addTestCase(
      device1,
      AndroidTestCase("testid1", "method1", "class1", "package1", AndroidTestCaseResult.PASSED),
    )

    // Assert that each column's preferred width is set to its default value when the table is created.
    assertThat(androidTestResultsUserPreferencesManager.getUserPreferredColumnWidth("Tests", 0)).isEqualTo(360)
    assertThat(androidTestResultsUserPreferencesManager.getUserPreferredColumnWidth("Duration", 0)).isEqualTo(90)
    assertThat(androidTestResultsUserPreferencesManager.getUserPreferredColumnWidth("deviceName1", 0)).isEqualTo(120)

    val view = table.getTableViewForTesting()

    // Resize Tests column's width.
    view.tableHeader.columnModel.getColumn(0).width = 400

    view.tableHeader.mouseListeners.forEach {
      it.mouseReleased(MouseEvent(view.tableHeader, MouseEvent.MOUSE_RELEASED, System.currentTimeMillis(), 0, 0, 0, 1, false))
    }

    // Assert that the Tests column's width has been updated.
    assertThat(androidTestResultsUserPreferencesManager.getUserPreferredColumnWidth("Tests", 0)).isEqualTo(400)
    assertThat(androidTestResultsUserPreferencesManager.getUserPreferredColumnWidth("Duration", 0)).isEqualTo(90)
    assertThat(androidTestResultsUserPreferencesManager.getUserPreferredColumnWidth("deviceName1", 0)).isEqualTo(120)
  }

  @Test
  fun tableShouldRetainSelectionAfterDataIsUpdated() {
    val table =
      AndroidTestResultsTableView(
        mockListener,
        projectRule.project,
        mockModule,
        mockLogger,
        mockAndroidTestResultsUserPreferencesManager,
        mockTestResultsPsiElementProvider,
      )
    val device1 = device("deviceId1", "deviceName1")
    val device2 = device("deviceId2", "deviceName2")

    table.addDevice(device1)
    table.addTestCase(
      device1,
      AndroidTestCase("testid1", "method1", "class1", "package1", AndroidTestCaseResult.PASSED),
    )

    // Select the test case 1.
    table.getTableViewForTesting().setColumnSelectionInterval(0, 0)
    table.getTableViewForTesting().selectionModel.setSelectionInterval(2, 2)

    // Then, the test case 2 is added to the table.
    table.addTestCase(device1, AndroidTestCase("testid2", "method2", "class2", "package2", AndroidTestCaseResult.FAILED))

    // Make sure the test method1 is still being selected.
    assertThat(table.getTableViewForTesting().selectedObject?.methodName).isEqualTo("method1")

    // Next, we add a new device.
    table.addDevice(device2)
    table.addTestCase(device2, AndroidTestCase("testid1", "method1", "class1", "package1", AndroidTestCaseResult.SKIPPED))
    table.addTestCase(device2, AndroidTestCase("testid2", "method2", "class2", "package2", AndroidTestCaseResult.SKIPPED))

    // Again, make sure the test method1 is still being selected.
    assertThat(table.getTableViewForTesting().selectedObject?.methodName).isEqualTo("method1")
  }

  @Test
  fun tableShouldImplementDataProviderAndProvideJavaPsiElementForSelectedRow() {
    val mockPsiClass = mock<PsiClass>()
    val mockPsiMethod = mock<PsiMethod>()
    whenever(mockPsiClass.name).thenReturn("myTestClassName")
    whenever(mockPsiClass.isValid).thenReturn(true)
    whenever(mockPsiClass.project).thenReturn(projectRule.project)
    whenever(mockPsiMethod.name).thenReturn("myTestMethodName")
    whenever(mockPsiMethod.isValid).thenReturn(true)
    whenever(mockPsiMethod.project).thenReturn(projectRule.project)

    val table =
      AndroidTestResultsTableView(
        mockListener,
        projectRule.project,
        mockModule,
        mockLogger,
        mockAndroidTestResultsUserPreferencesManager,
        mockTestResultsPsiElementProvider,
      )
    assertThat(table.getTableViewForTesting()).isInstanceOf(UiDataProvider::class.java)

    val device1 = device("deviceId1", "deviceName1")
    val testCase = AndroidTestCase("testid1", "myTestMethodName", "mytestclass", "mytestpackage")
    table.addTestCase(device1, testCase)

    // Select the test case 1.
    whenever(
        mockTestResultsPsiElementProvider.getPsiElement(
          eq(projectRule.project),
          argThat { it.methodName == "myTestMethodName" },
          eq(mockModule),
        )
      )
      .thenReturn(mockPsiMethod)
    table.getTableViewForTesting().setColumnSelectionInterval(0, 0)
    table.getTableViewForTesting().selectionModel.setSelectionInterval(2, 2)
    run {
      val dataContext = IdeUiService.getInstance().createUiDataContext(table.getTableViewForTesting())
      val data = CommonDataKeys.PSI_ELEMENT.getData(dataContext)
      assertThat(data).isInstanceOf(JvmMethod::class.java)
      assertThat((data as JvmMethod).name).isEqualTo("myTestMethodName")

      val location = Location.DATA_KEY.getData(dataContext)
      assertThat(location).isInstanceOf(PsiLocation::class.java)
      assertThat((location as PsiLocation<*>).psiElement).isSameAs(mockPsiMethod)
    }

    // Select the test class.
    whenever(
        mockTestResultsPsiElementProvider.getPsiElement(eq(projectRule.project), argThat { it.className == "mytestclass" }, eq(mockModule))
      )
      .thenReturn(mockPsiClass)
    table.getTableViewForTesting().selectionModel.setSelectionInterval(1, 1)
    run {
      val dataContext = IdeUiService.getInstance().createUiDataContext(table.getTableViewForTesting())
      val dataForClass = CommonDataKeys.PSI_ELEMENT.getData(dataContext)
      assertThat(dataForClass).isInstanceOf(PsiClass::class.java)
      assertThat((dataForClass as PsiClass).name).isEqualTo("myTestClassName")

      val locationForClass = Location.DATA_KEY.getData(dataContext)
      assertThat(locationForClass).isInstanceOf(PsiLocation::class.java)
      assertThat((locationForClass as PsiLocation<*>).psiElement).isSameAs(mockPsiClass)
      val runConfiguration = RunConfiguration.DATA_KEY.getData(dataContext)
      assertThat(runConfiguration).isInstanceOf(AndroidTestRunConfiguration::class.java)
    }

    // Clear the selection.
    table.clearSelection()
    run {
      val dataContext = IdeUiService.getInstance().createUiDataContext(table.getTableViewForTesting())
      assertThat(CommonDataKeys.PSI_ELEMENT.getData(dataContext)).isNull()
      assertThat(Location.DATA_KEY.getData(dataContext)).isNull()
    }
  }

  @Test
  fun doubleClickOnTableShouldOpenTestSourceCode() {
    val mockDataProvider = mock<DataProvider>()
    TestApplicationManager.getInstance().setDataProvider(mockDataProvider, disposableRule.disposable)

    val table =
      AndroidTestResultsTableView(
        mockListener,
        projectRule.project,
        mockModule,
        mockLogger,
        mockAndroidTestResultsUserPreferencesManager,
        mockTestResultsPsiElementProvider,
      )
    val tableView = table.getTableViewForTesting()

    table.addTestCase(device("deviceId1", "deviceName1"), AndroidTestCase("testid1", "myTestMethodName", "mytestclass", "mytestpackage"))

    // Double click on the table.
    val doubleClickEvent = MouseEvent(tableView, 0, 0, 0, 0, 0, /* clickCount= */ 2, false)
    tableView.mouseListeners.forEach { it.mouseClicked(doubleClickEvent) }

    // We cannot directly check whether or not the source code is opened, so we test it indirectly
    // by verifying that the navigatable array lookup is made.
    verify(mockDataProvider, atLeast(1)).getData(eq(CommonDataKeys.NAVIGATABLE_ARRAY.name))

    verify(mockLogger).reportClickInteraction(ParallelAndroidTestReportUiEvent.UiElement.TEST_SUITE_VIEW_TABLE_ROW)
  }

  @Test
  fun expandAllAndCollapseAllAction() {
    val table =
      AndroidTestResultsTableView(
        mockListener,
        projectRule.project,
        mockModule,
        mockLogger,
        mockAndroidTestResultsUserPreferencesManager,
        mockTestResultsPsiElementProvider,
      )
    val device1 = device("deviceId1", "deviceName1")
    table.addDevice(device1)
    table.addTestCase(device1, AndroidTestCase("testid1", "method1", "class1", "package1"))
    table.addTestCase(device1, AndroidTestCase("testid2", "method2", "class1", "package1"))
    table.addTestCase(device1, AndroidTestCase("testid3", "method1", "class2", "package1"))

    val expandAllAction = table.createExpandAllAction()
    val collapseAllAction = table.createCollapseAllAction()

    val tableView = table.getTableViewForTesting()
    assertThat(tableView.rowCount).isEqualTo(6)
    assertThat(tableView.getItem(0).getFullTestCaseName()).isEqualTo("")
    assertThat(tableView.getItem(1).getFullTestCaseName()).isEqualTo("package1.class1.")
    assertThat(tableView.getItem(2).getFullTestCaseName()).isEqualTo("package1.class1.method1")
    assertThat(tableView.getItem(3).getFullTestCaseName()).isEqualTo("package1.class1.method2")
    assertThat(tableView.getItem(4).getFullTestCaseName()).isEqualTo("package1.class2.")
    assertThat(tableView.getItem(5).getFullTestCaseName()).isEqualTo("package1.class2.method1")

    collapseAllAction.actionPerformed(mock())

    assertThat(tableView.rowCount).isEqualTo(1)
    assertThat(tableView.getItem(0).getFullTestCaseName()).isEqualTo("")

    expandAllAction.actionPerformed(mock())

    assertThat(tableView.rowCount).isEqualTo(6)
    assertThat(tableView.getItem(0).getFullTestCaseName()).isEqualTo("")
    assertThat(tableView.getItem(1).getFullTestCaseName()).isEqualTo("package1.class1.")
    assertThat(tableView.getItem(2).getFullTestCaseName()).isEqualTo("package1.class1.method1")
    assertThat(tableView.getItem(3).getFullTestCaseName()).isEqualTo("package1.class1.method2")
    assertThat(tableView.getItem(4).getFullTestCaseName()).isEqualTo("package1.class2.")
    assertThat(tableView.getItem(5).getFullTestCaseName()).isEqualTo("package1.class2.method1")
  }

  @Test
  fun navigateToPrevAndNextFailedTestAction() {
    val table =
      AndroidTestResultsTableView(
        mockListener,
        projectRule.project,
        mockModule,
        mockLogger,
        mockAndroidTestResultsUserPreferencesManager,
        mockTestResultsPsiElementProvider,
      )
    val device1 = device("deviceId1", "deviceName1")
    table.addDevice(device1)
    table.addTestCase(device1, AndroidTestCase("testid1", "method1", "class1", "package1", AndroidTestCaseResult.FAILED))
    table.addTestCase(device1, AndroidTestCase("testid2", "method2", "class1", "package1", AndroidTestCaseResult.PASSED))
    table.addTestCase(device1, AndroidTestCase("testid3", "method1", "class2", "package1", AndroidTestCaseResult.FAILED))

    val prevFailedTestAction = table.createNavigateToPreviousFailedTestAction()
    val nextFailedTestAction = table.createNavigateToNextFailedTestAction()
    val tableView = table.getTableViewForTesting()
    val mockActionEvent = mock<AnActionEvent>()
    whenever(mockActionEvent.project).thenReturn(projectRule.project)

    assertThat(tableView.selectedObject).isNull()
    nextFailedTestAction.actionPerformed(mockActionEvent)
    assertThat(tableView.selectedObject?.getFullTestCaseName()).isEqualTo("package1.class1.method1")
    nextFailedTestAction.actionPerformed(mockActionEvent)
    assertThat(tableView.selectedObject?.getFullTestCaseName()).isEqualTo("package1.class2.method1")
    nextFailedTestAction.actionPerformed(mockActionEvent) // No more next failed tests so nothing happens.
    assertThat(tableView.selectedObject?.getFullTestCaseName()).isEqualTo("package1.class2.method1")
    prevFailedTestAction.actionPerformed(mockActionEvent)
    assertThat(tableView.selectedObject?.getFullTestCaseName()).isEqualTo("package1.class1.method1")
    prevFailedTestAction.actionPerformed(mockActionEvent) // No more prev failed tests so nothing happens.
    assertThat(tableView.selectedObject?.getFullTestCaseName()).isEqualTo("package1.class1.method1")
  }

  @Test
  fun setTestSuiteResult() {
    val table =
      AndroidTestResultsTableView(
        mockListener,
        projectRule.project,
        mockModule,
        mockLogger,
        mockAndroidTestResultsUserPreferencesManager,
        mockTestResultsPsiElementProvider,
      )
    val device1 = device("deviceId1", "deviceName1")

    table.addDevice(device1)

    // No test cases are finished yet.
    assertThat(table.getTableViewForTesting().rowCount).isEqualTo(1)
    assertThat(table.getTableViewForTesting().getItem(0).getTestResultSummary()).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(0).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.SCHEDULED)

    // Test cancelled.
    table.setTestSuiteResultForDevice(device1, AndroidTestSuiteResult.CANCELLED)

    assertThat(table.getTableViewForTesting().getItem(0).getTestResultSummary()).isEqualTo(AndroidTestCaseResult.CANCELLED)
    assertThat(table.getTableViewForTesting().getItem(0).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.CANCELLED)

    // Clear the test suite result. This is used when a re-run is scheduled after an APK installation failure.
    table.setTestSuiteResultForDevice(device1, null)

    assertThat(table.getTableViewForTesting().getItem(0).getTestResultSummary()).isEqualTo(AndroidTestCaseResult.SCHEDULED)
    assertThat(table.getTableViewForTesting().getItem(0).getTestCaseResult(device1)).isEqualTo(AndroidTestCaseResult.SCHEDULED)
  }

  @Test
  fun setTestResultStatsForListOfDevices() {
    val table =
      AndroidTestResultsTableView(
        mockListener,
        projectRule.project,
        mockModule,
        mockLogger,
        mockAndroidTestResultsUserPreferencesManager,
        mockTestResultsPsiElementProvider,
      )
    val device1 = device("deviceId1", "deviceName1")
    val device2 = device("deviceId2", "deviceName2")

    table.addDevice(device1)
    table.addDevice(device2)

    val testCase1 = AndroidTestCase("testid1", "method1", "class1", "package1")

    table.addTestCase(device1, testCase1)
    table.addTestCase(device2, testCase1)
    testCase1.result = AndroidTestCaseResult.PASSED

    assertThat(table.getTableViewForTesting().getItem(0).getTestResultSummaryText(listOf(device1))).isEqualTo("1/1")
    assertThat(table.getTableViewForTesting().getItem(0).getTestResultSummaryText(listOf(device2))).isEqualTo("1/1")
    assertThat(table.getTableViewForTesting().getItem(0).getTestResultSummaryText(listOf(device1, device2))).isEqualTo("2/2")
    assertThat(table.getTableViewForTesting().getItem(0).getTestResultSummary(listOf(device1))).isEqualTo(AndroidTestCaseResult.PASSED)
    assertThat(table.getTableViewForTesting().getItem(0).getTestResultSummary(listOf(device2))).isEqualTo(AndroidTestCaseResult.PASSED)
    assertThat(table.getTableViewForTesting().getItem(0).getTestResultSummary(listOf(device1, device2)))
      .isEqualTo(AndroidTestCaseResult.PASSED)
    assertThat(table.getTableViewForTesting().getItem(0).getResultStats(listOf(device1)).passed).isEqualTo(1)
    assertThat(table.getTableViewForTesting().getItem(0).getResultStats(listOf(device2)).passed).isEqualTo(1)
    assertThat(table.getTableViewForTesting().getItem(0).getResultStats(listOf(device1, device2)).passed).isEqualTo(2)
  }

  @Test
  fun countSkippedTestCases() {
    val table =
      AndroidTestResultsTableView(
        mockListener,
        projectRule.project,
        mockModule,
        mockLogger,
        mockAndroidTestResultsUserPreferencesManager,
        mockTestResultsPsiElementProvider,
      )
    val device1 = device("deviceId1", "deviceName1")

    table.addDevice(device1)

    val testCase1 = AndroidTestCase("testid1", "method1", "class1", "package1")
    val testCase2 = AndroidTestCase("testid2", "method2", "class1", "package1")

    table.addTestCase(device1, testCase1)
    table.addTestCase(device1, testCase2)
    testCase1.result = AndroidTestCaseResult.SKIPPED
    testCase2.result = AndroidTestCaseResult.PASSED

    assertThat(table.getTableViewForTesting().getItem(0).getTestResultSummaryText(listOf(device1))).isEqualTo("1/1")
  }

  @Test
  fun selectAndroidTestCase() {
    val table =
      AndroidTestResultsTableView(
        mockListener,
        projectRule.project,
        mockModule,
        mockLogger,
        mockAndroidTestResultsUserPreferencesManager,
        mockTestResultsPsiElementProvider,
      )
    val device1 = device("deviceId1", "deviceName1")
    table.addDevice(device1)

    val testCases =
      arrayOf(
        AndroidTestCase("testid1", "method1", "class1", "package1", AndroidTestCaseResult.FAILED),
        AndroidTestCase("testid2", "method2", "class1", "package1", AndroidTestCaseResult.PASSED),
        AndroidTestCase("testid3", "method1", "class2", "package1", AndroidTestCaseResult.FAILED),
      )

    testCases.forEach { table.addTestCase(device1, it) }

    val tableView = table.getTableViewForTesting()

    assertThat(tableView.selectedObject).isNull()
    table.selectAndroidTestCase(testCases[0])
    assertThat(tableView.selectedObject?.getFullTestCaseName()).isEqualTo("package1.class1.method1")
    table.selectAndroidTestCase(testCases[1])
    assertThat(tableView.selectedObject?.getFullTestCaseName()).isEqualTo("package1.class1.method2")
    table.selectAndroidTestCase(testCases[2])
    assertThat(tableView.selectedObject?.getFullTestCaseName()).isEqualTo("package1.class2.method1")

    // Nothing happens if you select a test case that doesn't exist.
    table.selectAndroidTestCase(AndroidTestCase("does not exist", "", "", ""))
    assertThat(tableView.selectedObject?.getFullTestCaseName()).isEqualTo("package1.class2.method1")
  }
}
