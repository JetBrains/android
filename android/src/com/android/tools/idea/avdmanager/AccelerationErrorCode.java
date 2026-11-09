/*
 * Copyright (C) 2015 The Android Open Source Project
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
package com.android.tools.idea.avdmanager;

import static com.android.sdklib.internal.avd.EmulatorPackage.QEMU_NEXT_PACKAGE_NAME;
import static com.android.tools.idea.avdmanager.AccelerationErrorSolution.SOLUTION_ACCELERATION_NOT_SUPPORTED;
import static com.android.tools.idea.avdmanager.AccelerationErrorSolution.SOLUTION_TURN_OFF_HYPER_V;
import static com.android.tools.idea.avdmanager.AccelerationErrorSolution.SolutionCode;
import static com.android.tools.idea.avdmanager.AccelerationErrorSolution.SolutionCode.DOWNLOAD_EMULATOR;
import static com.android.tools.idea.avdmanager.AccelerationErrorSolution.SolutionCode.DOWNLOAD_QEMU_NEXT;
import static com.android.tools.idea.avdmanager.AccelerationErrorSolution.SolutionCode.ENABLE_WHPX;
import static com.android.tools.idea.avdmanager.AccelerationErrorSolution.SolutionCode.INSTALL_AEHD;
import static com.android.tools.idea.avdmanager.AccelerationErrorSolution.SolutionCode.INSTALL_KVM;
import static com.android.tools.idea.avdmanager.AccelerationErrorSolution.SolutionCode.NONE;
import static com.android.tools.idea.avdmanager.AccelerationErrorSolution.SolutionCode.REINSTALL_AEHD;
import static com.android.tools.idea.avdmanager.AccelerationErrorSolution.SolutionCode.TURNOFF_HYPER_V;
import static com.android.tools.idea.avdmanager.AccelerationErrorSolution.SolutionCode.UPDATE_EMULATOR;
import static com.android.tools.idea.avdmanager.AccelerationErrorSolution.SolutionCode.UPDATE_PLATFORM_TOOLS;
import static com.android.tools.idea.avdmanager.AccelerationErrorSolution.SolutionCode.UPDATE_SYSTEM_IMAGES;
import static com.android.tools.idea.avdmanager.AccelerationErrorSolution.SolutionCode.UPDATE_WHPX;
import static com.android.tools.idea.avdmanager.EmulatorAccelerationCheck.MINIMUM_EMULATOR_VERSION;

import com.android.SdkConstants;
import com.android.tools.idea.flags.StudioFlags;
import com.intellij.openapi.application.ApplicationNamesInfo;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.util.system.OS;
import org.jetbrains.annotations.NotNull;

/**
 * Error codes returned by "emulator -accel-check".
 * Each error code include a description os what is wrong (problem) and a solution.
 */
public enum AccelerationErrorCode {
  ALREADY_INSTALLED(0, "", NONE, ""),
  NESTED_NOT_SUPPORTED(1, "HAXM is deprecated and should be uninstalled.", NONE, "Please use the latest emulator and follow https://developer.android.com/studio/run/emulator-acceleration#vm-windows to configure WHPX or AEHD instead"),
  INTEL_REQUIRED(2, "HAXM is deprecated and should be uninstalled.", NONE, "Please use the latest emulator and follow https://developer.android.com/studio/run/emulator-acceleration#vm-windows to configure WHPX or AEHD instead"),
  NO_CPU_SUPPORT(3, "Your CPU does not support required features (VT-x or SVM).", NONE, SOLUTION_ACCELERATION_NOT_SUPPORTED),
  NO_CPU_VTX_SUPPORT(4, "Your CPU does not support VT-x.", NONE, SOLUTION_ACCELERATION_NOT_SUPPORTED),
  NO_CPU_NX_SUPPORT(5, "Your CPU does not support NX.", NONE, SOLUTION_ACCELERATION_NOT_SUPPORTED),
  ACCELERATION_NOT_INSTALLED_LINUX(6, "KVM is not installed.", INSTALL_KVM, "Enable Linux KVM for better emulation performance."),
  ACCELERATION_NOT_INSTALLED_WIN_AEHD(6, "Android Emulator hypervisor driver is not installed.", INSTALL_AEHD, "Install Android Emulator hypervisor driver for better emulation performance."),
  ACCELERATION_NOT_INSTALLED_WIN_WHPX(6, "Windows Hypervisor Platform is not enabled.", ENABLE_WHPX, "Enable Windows Hypervisor Platform."),
  ACCELERATION_OBSOLETE(7, "Virtual machine acceleration driver is out-of-date.", REINSTALL_AEHD, "Reinstall Android Emulator hypervisor driver."),
  DEV_NOT_FOUND_LINUX(8, "/dev/kvm is not found.", NONE, "Enable VT-x in your BIOS security settings, ensure that your Linux distro has working KVM module."),
  DEV_NOT_FOUND_WIN(8, "Android Emulator hypervisor driver device is not found.", NONE, "Enable VT-x in your BIOS security settings, ensure that Android Emulator hypervisor driver is installed properly. Try disabling 3rd party security software if the problem still occurs."),
  VT_DISABLED(9, "VT-x is disabled in BIOS.", NONE, "Enable VT-x in your BIOS security settings (refer to documentation for your computer)."),
  NX_DISABLED(10, "NX is disabled in BIOS.", NONE, "Enable NX in your BIOS settings (refer to documentation for your computer)."),
  DEV_PERMISSION_LINUX(11, "/dev/kvm device: permission denied.", NONE, "Grant current user access to /dev/kvm"),
  DEV_PERMISSION_WIN(11, "Android Emulator hypervisor driver device: permission denied.", REINSTALL_AEHD, "Reinstall Android Emulator hypervisor driver."),
  DEV_OPEN_FAILED_LINUX(12, "/dev/kvm device: open failed.", NONE, "Grant current user access to /dev/kvm"),
  DEV_OPEN_FAILED_WIN(12, "Android Emulator hypervisor driver device: open failed.", REINSTALL_AEHD, "Reinstall Android Emulator hypervisor driver."),
  DEV_IOCTL_FAILED_LINUX(13, "/dev/kvm device: ioctl denied.", NONE, "Upgrade your kernel."),
  DEV_IOCTL_FAILED_WIN(13, "Android Emulator hypervisor driver device: ioctl denied.", REINSTALL_AEHD, "Reinstall Android Emulator hypervisor driver."),
  DEV_OBSOLETE_LINUX(14, "KVM module is too old.", NONE, "Upgrade your kernel."),
  DEV_OBSOLETE_WIN(14, "Virtual machine acceleration driver out-of-date.", REINSTALL_AEHD, "Reinstall Android Emulator hypervisor driver."),
  HYPER_V_ENABLED(15, "Android Emulator is incompatible with Hyper-V.", TURNOFF_HYPER_V, SOLUTION_TURN_OFF_HYPER_V),
  WHPX_RECOMMENDED(16, "Update to Windows Hypervisor Platform by Jan 1, 2027 to continue using the emulator", UPDATE_WHPX, "Enable Windows Hypervisor Platform."),
  EMULATOR_ERROR(138, "Accelerator Detection Problem.", NONE, "Please file a bug against Android Studio."),
  UNKNOWN_ERROR(-1, "Unknown Error", NONE, "Please file a bug against Android Studio."),
  NO_EMULATOR_INSTALLED(-2, "No emulator installed", DOWNLOAD_EMULATOR, "Please download the emulator."),
  EMULATOR_UPDATE_REQUIRED(-3, "The currently installed emulator is no longer supported by this version of Android Studio.", UPDATE_EMULATOR, "Please update the emulator to version " + MINIMUM_EMULATOR_VERSION + " or later."),
  NOT_ENOUGH_MEMORY(-4, "Not enough memory to run the AVD", NONE, "Get more available memory for the AVD"),
  HAXM_REQUIRES_WINDOWS(-5, "HAXM is deprecated.", NONE, "Please file a bug against Android Studio."),
  PLATFORM_TOOLS_UPDATE_ADVISED(-6, "Platform tools update is available", UPDATE_PLATFORM_TOOLS, "Please download platform tools"),
  SYSTEM_IMAGE_UPDATE_ADVISED(-7, "System image update is available", UPDATE_SYSTEM_IMAGES, "Please update system images"),
  HAXM_REQUIRES_INTEL_CPU(-8, "HAXM is deprecated and should be uninstalled.", NONE, "Please use the latest emulator and follow https://developer.android.com/studio/run/emulator-acceleration#vm-windows to configure WHPX or AEHD instead"),
  AEHD_REQUIRES_WINDOWS(-9, "Android Emulator hypervisor driver can only be installed on Windows.", NONE, "Please file a bug against Android Studio."),
  MACOS_VERSION_TOO_OLD(-10, "The Android Emulator requires macOS 12.7 or newer.", NONE, "Please upgrade to a newer version of macOS."),
  QEMU_NEXT_REQUIRED(-11, QEMU_NEXT_PACKAGE_NAME + " is not installed.", DOWNLOAD_QEMU_NEXT, "Please download " + QEMU_NEXT_PACKAGE_NAME + ".");

  private int myErrorCode;
  private String myProblem;
  private SolutionCode mySolution;
  private String mySolutionMessage;

  AccelerationErrorCode(int code, @NotNull String problem, @NotNull SolutionCode solution, @NotNull String solutionMessage) {
    myErrorCode = code;
    myProblem = problem;
    mySolution = solution;
    mySolutionMessage = solutionMessage;
  }

  public int getErrorCode() {
    return myErrorCode;
  }

  public String getProblem() {
    // JetBrains patch (RIDER-140168): Replace "Android Studio" with the current product name.
    return myProblem == null ? null : myProblem.replace("Android Studio", ApplicationNamesInfo.getInstance().getFullProductName());
  }

  void setProblem(String problem) {
    myProblem = problem;
  }

  public SolutionCode getSolution() {
    return mySolution;
  }

  public String getSolutionMessage() {
    // JetBrains patch (RIDER-140168): Replace "Android Studio" with the current product name.
    return mySolutionMessage == null
           ? null
           : mySolutionMessage.replace("Android Studio", ApplicationNamesInfo.getInstance().getFullProductName());
  }

  public boolean isInfo() {
    return this == WHPX_RECOMMENDED;
  }

  public static AccelerationErrorCode fromExitCode(int code) {
    return switch (code) {
      case   0 -> ALREADY_INSTALLED;
      case   3 -> NO_CPU_SUPPORT;
      case   4 -> NO_CPU_VTX_SUPPORT;
      case   5 -> NO_CPU_NX_SUPPORT;
      case   6 -> OS.CURRENT == OS.Linux ? ACCELERATION_NOT_INSTALLED_LINUX :
                  OS.CURRENT == OS.Windows ? ((StudioFlags.EMULATOR_AEHD_TO_WHPX_CONVERSION.get()) ? ACCELERATION_NOT_INSTALLED_WIN_WHPX : ACCELERATION_NOT_INSTALLED_WIN_AEHD) :
                  UNKNOWN_ERROR;
      case   8 -> OS.CURRENT == OS.Linux ? DEV_NOT_FOUND_LINUX :
                  OS.CURRENT == OS.Windows ? DEV_NOT_FOUND_WIN :
                  UNKNOWN_ERROR;
      case   9 -> VT_DISABLED;
      case  10 -> NX_DISABLED;
      case  11 -> OS.CURRENT == OS.Linux ? DEV_PERMISSION_LINUX :
                  OS.CURRENT == OS.Windows ? DEV_PERMISSION_WIN :
                  UNKNOWN_ERROR;
      case  12 -> OS.CURRENT == OS.Linux ? DEV_OPEN_FAILED_LINUX :
                  OS.CURRENT == OS.Windows ? DEV_OPEN_FAILED_WIN :
                  UNKNOWN_ERROR;
      case  13 -> OS.CURRENT == OS.Linux ? DEV_IOCTL_FAILED_LINUX :
                  OS.CURRENT == OS.Windows ? DEV_IOCTL_FAILED_WIN :
                  UNKNOWN_ERROR;
      case  14 -> OS.CURRENT == OS.Linux ? DEV_OBSOLETE_LINUX :
                  OS.CURRENT == OS.Windows ? DEV_OBSOLETE_WIN :
                  UNKNOWN_ERROR;
      case  15 -> HYPER_V_ENABLED;
      case 134 -> OS.CURRENT == OS.macOS && !OS.CURRENT.isAtLeast(12, 7) ? MACOS_VERSION_TOO_OLD :
                  UNKNOWN_ERROR;
      default -> {
        Logger.getInstance(AccelerationErrorCode.class).warn(SdkConstants.FN_EMULATOR_CHECK + " terminated with code " + code);
        yield UNKNOWN_ERROR;
      }
    };
  }
}
