// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.android.tools.idea.avdmanager

import com.android.tools.idea.avdmanager.AccelerationErrorCode.AEHD_REQUIRES_WINDOWS
import com.android.tools.idea.avdmanager.AccelerationErrorCode.EMULATOR_ERROR
import com.android.tools.idea.avdmanager.AccelerationErrorCode.EMULATOR_UPDATE_REQUIRED
import com.android.tools.idea.avdmanager.AccelerationErrorCode.HAXM_REQUIRES_WINDOWS
import com.android.tools.idea.avdmanager.AccelerationErrorCode.UNKNOWN_ERROR
import com.android.tools.idea.avdmanager.AccelerationErrorSolution.SolutionCode.NONE
import com.android.tools.idea.avdmanager.AccelerationErrorSolution.SolutionCode.UPDATE_EMULATOR
import com.intellij.openapi.application.ApplicationNamesInfo
import org.jetbrains.android.util.AndroidBundle
import org.junit.Assert.assertEquals
import org.junit.Test

class AccelerationErrorCodeTest {
  @Test
  fun bugReportsUseCurrentProduct() {
    val product = ApplicationNamesInfo.getInstance().fullProductName
    for (error in listOf(EMULATOR_ERROR, UNKNOWN_ERROR, HAXM_REQUIRES_WINDOWS, AEHD_REQUIRES_WINDOWS)) {
      assertEquals(error.name, "Please file a bug against $product.", error.solutionMessage)
    }
  }

  @Test
  fun unsupportedEmulatorUsesCurrentProduct() {
    val product = ApplicationNamesInfo.getInstance().fullProductName
    assertEquals(
      "The currently installed emulator is no longer supported by this version of $product.",
      EMULATOR_UPDATE_REQUIRED.problem,
    )
    assertEquals(
      "Please update the emulator to version $MINIMUM_EMULATOR_VERSION or later.",
      EMULATOR_UPDATE_REQUIRED.solutionMessage,
    )
  }

  @Test
  fun localizedMessagesSupportAllProducts() {
    for (product in listOf("Android Studio", "IntelliJ IDEA", "JetBrains Rider")) {
      assertEquals("Please file a bug against $product.", AndroidBundle.message("avd.acceleration.error.report.bug", product))
      assertEquals(
        "The currently installed emulator is no longer supported by this version of $product.",
        AndroidBundle.message("avd.acceleration.error.emulator.unsupported", product),
      )
    }
  }

  @Test
  fun errorCodesAndSolutionsStayUnchanged() {
    for ((error, code) in listOf(EMULATOR_ERROR to 138, UNKNOWN_ERROR to -1, HAXM_REQUIRES_WINDOWS to -5, AEHD_REQUIRES_WINDOWS to -9)) {
      assertEquals(error.name, code, error.errorCode)
      assertEquals(error.name, NONE, error.solution)
    }
    assertEquals(-3, EMULATOR_UPDATE_REQUIRED.errorCode)
    assertEquals(UPDATE_EMULATOR, EMULATOR_UPDATE_REQUIRED.solution)
    assertEquals("Accelerator Detection Problem.", EMULATOR_ERROR.problem)
    assertEquals("Unknown Error", UNKNOWN_ERROR.problem)
    assertEquals("HAXM is deprecated.", HAXM_REQUIRES_WINDOWS.problem)
    assertEquals("Android Emulator hypervisor driver can only be installed on Windows.", AEHD_REQUIRES_WINDOWS.problem)
  }
}
