/*
 * Copyright (C) 2018 The Android Open Source Project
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
package com.android.tools.idea.run;

import static com.android.tools.idea.run.AndroidRunConfiguration.LAUNCH_DEEP_LINK;
import static com.android.tools.idea.run.configuration.execution.TestUtilsKt.createApp;
import static com.android.tools.idea.run.configuration.execution.TestUtilsKt.createConnectedDevice;
import static com.android.tools.idea.util.ModuleExtensionsKt.getAndroidFacet;
import static java.lang.reflect.Modifier.isStatic;
import static org.junit.Assert.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.android.adblib.ConnectedDevice;
import com.android.adblib.DeviceSelector;
import com.android.adblib.testing.FakeAdbSession;
import com.android.ddmlib.IDevice;
import com.android.flags.junit.FlagRule;
import com.android.sdklib.AndroidVersion;
import com.android.testutils.TestUtils;
import com.android.tools.deployer.model.App;
import com.android.tools.idea.execution.common.debug.AndroidDebuggerContext;
import com.android.tools.idea.execution.common.debug.impl.java.AndroidJavaDebugger;
import com.android.tools.idea.execution.common.stats.RunStats;
import com.android.tools.idea.flags.StudioFlags;
import com.android.tools.idea.run.activity.launch.DeepLinkLaunch;
import com.android.tools.idea.run.activity.launch.LaunchOptionState;
import com.android.tools.idea.run.editor.NoApksProvider;
import com.android.tools.idea.testing.AndroidProjectRule;
import com.intellij.execution.configurations.ConfigurationFactory;
import com.intellij.execution.ui.ConsoleView;
import com.intellij.openapi.util.JDOMExternalizerUtil;
import com.intellij.openapi.util.JDOMUtil;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.jdom.Element;
import org.jdom.JDOMException;
import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.mockito.Mockito;

public class AndroidRunConfigurationTest {
  @Rule
  public AndroidProjectRule myProjectRule = AndroidProjectRule.inMemory();

  @Rule
  public FlagRule<Boolean> flagRule = new FlagRule<>(StudioFlags.DEPLOYER_USE_CONNECTED_DEVICE, true);

  private AndroidRunConfiguration myRunConfiguration;
  private final FakeAdbSession fakeSession = new FakeAdbSession();

  private Path dataPath = TestUtils.resolveWorkspacePath("tools/adt/idea/android/testData/runConfiguration/");

  /*
   * WARNING:
   *  This maps contains serialized fields from AndroidRunConfiguration and their corresponding types.
   *
   *  Modifying the types of these fields is highly dangerous and most likely NOT INTENDED as it
   *  runs into the risk of the current version of Studio not able to read the run configuration
   *  created by a previous version of Studio.
   *
   *  Furthermore, the compatibility does not raise any exceptions and can result in strange
   *  behaviors such build steps missing.
   */
  private final Map<String, String> ANDROID_RUN_CONFIG_FIELDS = Map.ofEntries(
    Map.entry("ANDROID_RUN_CONFIGURATION_SCHEMA_VERSION", "int"),
    Map.entry("DEPLOY", "boolean"),
    Map.entry("DEPLOY_APK_FROM_BUNDLE", "boolean"),
    Map.entry("DEPLOY_AS_INSTANT", "boolean"),
    Map.entry("ARTIFACT_NAME", "class java.lang.String"),
    Map.entry("PM_INSTALL_OPTIONS", "class java.lang.String"),
    Map.entry("ALL_USERS", "boolean"),
    Map.entry("ALWAYS_INSTALL_WITH_PM", "boolean"),
    Map.entry("ALLOW_ASSUME_VERIFIED", "boolean"),
    Map.entry("CLEAR_APP_STORAGE", "boolean"),
    Map.entry("DYNAMIC_FEATURES_DISABLED_LIST", "class java.lang.String"),
    Map.entry("ACTIVITY_EXTRA_FLAGS", "class java.lang.String"),
    Map.entry("MODE", "class java.lang.String"),
    Map.entry("RESTORE_ENABLED", "boolean"),
    Map.entry("RESTORE_FILE", "class java.lang.String"),
    Map.entry("RESTORE_FRESH_INSTALL_ONLY", "boolean")
    );

  private final Map<String, String> ANDROID_RUN_CONFIG_BASE_FIELDS = Map.ofEntries(
    Map.entry("CLEAR_LOGCAT", "boolean"),
    Map.entry("SHOW_LOGCAT_AUTOMATICALLY", "boolean")
  );

  @Before
  public void setUp() throws Exception {
    ConfigurationFactory configurationFactory = AndroidRunConfigurationType.getInstance().getFactory();
    myRunConfiguration = new AndroidRunConfiguration(myProjectRule.getProject(), configurationFactory);
  }

  @After
  public void tearDown() {
    fakeSession.close();
  }

  /**
   * Verifies that public fields, which are saved in configuration files (workspace.xml) are
   * not accidentally renamed or changed type.
   */
  @Test
  public void persistentFieldNamesAndTypes() {
    matchFields(myRunConfiguration.getClass(), ANDROID_RUN_CONFIG_FIELDS);
    matchFields(myRunConfiguration.getClass().getSuperclass(), ANDROID_RUN_CONFIG_BASE_FIELDS);
  }

  private static  <T> void matchFields(Class<T> target, Map<String, String> expectedFields) {
    for (Field field : target.getDeclaredFields()) {
      String name = field.getName();

      if (isStatic(field.getModifiers())) {
        continue;
      }

      if (!name.toUpperCase().equals(name)) {
        continue;
      }

      String actualType = field.getType().toString();
      String expectedType = expectedFields.get(field.getName());

      Assert.assertEquals(name + " should have type of " + expectedType + " instead of " + actualType,
                          expectedType, actualType);
    }

    for (String name : expectedFields.keySet()) {
      Assert.assertTrue(Arrays.stream(target.getDeclaredFields()).anyMatch(field -> field.getName().equals(name)));
    }
  }

  @Test
  public void testContributorsAmStartOptionsIsInlinedWithAmStartCommand() throws Exception {
    String deviceSerial = "1234";
    ConnectedDevice connectedDevice = createConnectedDevice(fakeSession, deviceSerial, AndroidVersion.VersionCodes.S_V2);
    DeviceSelector deviceSelector = DeviceSelector.Companion.fromSerialNumber(deviceSerial);
    String command = "am start -n com.example.mypackage/com.example.mypackage.MyActivity " +
        "-a android.intent.action.MAIN -c android.intent.category.LAUNCHER --start-profiler file";
    fakeSession.getDeviceServices().configureShellCommand(deviceSelector, command, "", "", 0);

    myRunConfiguration.setLaunchActivity("com.example.mypackage.MyActivity");

    ConsoleView consolePrinter = Mockito.mock(ConsoleView.class);
    IDevice device = Mockito.mock(IDevice.class);
    when(device.getVersion()).thenReturn(new AndroidVersion(AndroidVersion.VersionCodes.S_V2));

    final App app =
      createApp("com.example.mypackage", Collections.emptyList(), Collections.singletonList("com.example.mypackage.MyActivity"));
    myRunConfiguration.launch(app,
                              device,
                              connectedDevice,
                              getAndroidFacet(myProjectRule.getModule()),
                              "--start-profiler file",
                              false,
                              new NoApksProvider(),
                              consolePrinter,
                              new RunStats(myProjectRule.getProject()));
    assertEquals(List.of(command), fakeSession.getDeviceServices().getShellRequests().stream().map(r -> r.getCommand()).toList());
  }

  @Test
  public void testEmptyContributorsAmStartOptions() throws Exception {
    String deviceSerial = "1234";
    ConnectedDevice connectedDevice = createConnectedDevice(fakeSession, deviceSerial, AndroidVersion.VersionCodes.S_V2);
    DeviceSelector deviceSelector = DeviceSelector.Companion.fromSerialNumber(deviceSerial);
    String command1 = "am start -n com.example.mypackage/com.example.mypackage.MyActivity " +
        "-a android.intent.action.MAIN -c android.intent.category.LAUNCHER";
    String command2 = "am start -n com.example.mypackage/com.example.mypackage.MyActivity " +
        "-a android.intent.action.MAIN -c android.intent.category.LAUNCHER --splashscreen-show-icon";
    fakeSession.getDeviceServices().configureShellCommand(deviceSelector, command1, "", "", 0);
    fakeSession.getDeviceServices().configureShellCommand(deviceSelector, command2, "", "", 0);

    myRunConfiguration.setLaunchActivity("com.example.mypackage.MyActivity");

    ConsoleView consolePrinter = Mockito.mock(ConsoleView.class);
    IDevice device = Mockito.mock(IDevice.class);
    when(device.getVersion()).thenReturn(new AndroidVersion(AndroidVersion.VersionCodes.S_V2));
    final App app =
      createApp("com.example.mypackage", Collections.emptyList(), Collections.singletonList("com.example.mypackage.MyActivity"));
    myRunConfiguration.launch(app,
                              device,
                              connectedDevice,
                              getAndroidFacet(myProjectRule.getModule()),
                              "",
                              false,
                              new NoApksProvider(),
                              consolePrinter,
                              new RunStats(myProjectRule.getProject()));

    when(device.getVersion()).thenReturn(new AndroidVersion(AndroidVersion.VersionCodes.TIRAMISU));
    myRunConfiguration.launch(app,
                              device,
                              connectedDevice,
                              getAndroidFacet(myProjectRule.getModule()),
                              "",
                              false,
                              new NoApksProvider(),
                              consolePrinter,
                              new RunStats(myProjectRule.getProject()));
    assertEquals(List.of(command1, command2), fakeSession.getDeviceServices().getShellRequests().stream().map(r -> r.getCommand()).toList());
  }


  @Test
  public void testDeepLinkLaunch() throws Exception {

    testDeepLink("example://host/path", "", "am start -a android.intent.action.VIEW -c android.intent.category.BROWSABLE -d 'example://host/path'");
    testDeepLink("example://host/path", "-D", "am start -a android.intent.action.VIEW -c android.intent.category.BROWSABLE -d 'example://host/path' -D");
    testDeepLink("https://example.com/example?foo=bar&baz=duck", "", "am start -a android.intent.action.VIEW -c android.intent.category.BROWSABLE -d 'https://example.com/example?foo=bar&baz=duck'");
    testDeepLink("text'with'single'quotes", "", "am start -a android.intent.action.VIEW -c android.intent.category.BROWSABLE -d 'text'\\''with'\\''single'\\''quotes'");
    testDeepLink("example://host/path", "", "am start -a android.intent.action.VIEW -c android.intent.category.BROWSABLE -d 'example://host/path'");

  }

  @Test
  public void testDeserialization() throws IOException, JDOMException {
    File xmlFile = dataPath.resolve("config01.xml").toFile();
    myRunConfiguration.readExternal(JDOMUtil.load(xmlFile));

    // Simple Values
    Assert.assertTrue(myRunConfiguration.DEPLOY);
    Assert.assertTrue(myRunConfiguration.DEPLOY_APK_FROM_BUNDLE);
    Assert.assertTrue(myRunConfiguration.DEPLOY_AS_INSTANT);
    Assert.assertEquals("an artifact name", myRunConfiguration.ARTIFACT_NAME);
    Assert.assertEquals("some PM install options", myRunConfiguration.PM_INSTALL_OPTIONS);
    Assert.assertTrue(myRunConfiguration.ALL_USERS);
    Assert.assertFalse(myRunConfiguration.ALWAYS_INSTALL_WITH_PM);
    Assert.assertTrue(myRunConfiguration.CLEAR_APP_STORAGE);
    Assert.assertTrue(myRunConfiguration.ALLOW_ASSUME_VERIFIED);

    // Other States
    LaunchOptionState s1 = myRunConfiguration.getLaunchOptionState(myRunConfiguration.MODE);
    Assert.assertEquals("DEFAULT_ACTIVITY", s1.getId());

    DeepLinkLaunch.State s2 = (DeepLinkLaunch.State) myRunConfiguration.getLaunchOptionState(LAUNCH_DEEP_LINK);
    Assert.assertEquals("a very deep link", s2.DEEP_LINK);
  }

  @Test
  public void testSerialization() {
    myRunConfiguration.ARTIFACT_NAME = "CUSTOMIZED ARTIFACT NAME";
    Element output = new Element("configuration");
    myRunConfiguration.writeExternal(output);
    String xml = JDOMUtil.write(output);
    Assert.assertTrue(xml.contains("option name=\"ARTIFACT_NAME\" value=\"CUSTOMIZED ARTIFACT NAME\""));
  }

  // JetBrains patch: IntelliJ registers only the Java debugger, so a run configuration saved by Android Studio
  // with Auto, Hybrid or Native must keep that debugger type and its settings.
  @Test
  public void testSerializationKeepsSettingsOfDebuggersNotRegistered() throws IOException, JDOMException {
    assertSavedWithSettingsOfDebuggersNotRegistered(JDOMUtil.load(dataPath.resolve("config01.xml").toFile()));
  }

  // JetBrains patch: Android Studio files from before ATTACH_ON_WAIT_FOR_DEBUGGER must also keep their debugger settings.
  @Test
  public void testSerializationKeepsSettingsOfDebuggersNotRegisteredInFormatWithoutAttachOnWait() throws IOException, JDOMException {
    Element input = JDOMUtil.load(dataPath.resolve("config01.xml").toFile());
    for (Element debuggerState : input.getChildren()) {
      Element attachOnWait = JDOMExternalizerUtil.readOption(debuggerState, "ATTACH_ON_WAIT_FOR_DEBUGGER");
      if (attachOnWait != null) {
        attachOnWait.detach();
      }
    }
    assertSavedWithSettingsOfDebuggersNotRegistered(input);
  }

  private void assertSavedWithSettingsOfDebuggersNotRegistered(Element input) {
    myRunConfiguration.readExternal(input.clone());
    Element output = new Element("configuration");
    myRunConfiguration.writeExternal(output);

    Assert.assertEquals("Auto", JDOMExternalizerUtil.readField(output, "DEBUGGER_TYPE"));
    for (String debuggerId : List.of("Auto", "Hybrid", "Native")) {
      Element written = output.getChild(debuggerId);
      Assert.assertEquals(debuggerId, JDOMUtil.write(input.getChild(debuggerId)), written == null ? null : JDOMUtil.write(written));
    }
    assertEquals(1, output.getChildren("Profilers").size());
  }

  // JetBrains patch: IntelliJ has only the Java debugger, so a debugger that is not registered runs as the Java debugger.
  @Test
  public void testDebuggerNotRegisteredRunsAsJavaDebugger() throws IOException, JDOMException {
    myRunConfiguration.readExternal(JDOMUtil.load(dataPath.resolve("config01.xml").toFile()));
    AndroidDebuggerContext context = myRunConfiguration.getAndroidDebuggerContext();

    assertEquals(AndroidJavaDebugger.ID, context.getDebuggerType());
    assertEquals(AndroidJavaDebugger.ID, context.getAndroidDebugger().getId());
  }

  // JetBrains patch: a debugger type that the user sets after loading replaces the kept Android Studio type.
  @Test
  public void testDebuggerTypeChosenAfterLoadingIsSaved() throws IOException, JDOMException {
    myRunConfiguration.readExternal(JDOMUtil.load(dataPath.resolve("config01.xml").toFile()));
    AndroidDebuggerContext context = myRunConfiguration.getAndroidDebuggerContext();

    context.setDebuggerType(context.getDebuggerType());
    assertEquals("Auto", writtenDebuggerType());

    context.setDebuggerType("Other");
    assertEquals("Other", writtenDebuggerType());
  }

  // JetBrains patch: settings of debuggers that are not registered come only from the last read.
  @Test
  public void testReadingAgainForgetsDebuggersNotRegistered() throws IOException, JDOMException {
    Element input = JDOMUtil.load(dataPath.resolve("config01.xml").toFile());
    myRunConfiguration.readExternal(input.clone());
    input.removeChildren("Auto");
    JDOMExternalizerUtil.readOption(input, "DEBUGGER_TYPE").detach();
    myRunConfiguration.readExternal(input);

    Element output = new Element("configuration");
    myRunConfiguration.writeExternal(output);
    assertEquals(AndroidJavaDebugger.ID, JDOMExternalizerUtil.readField(output, "DEBUGGER_TYPE"));
    Assert.assertNull(output.getChild("Auto"));
  }

  private String writtenDebuggerType() {
    Element output = new Element("configuration");
    myRunConfiguration.writeExternal(output);
    return JDOMExternalizerUtil.readField(output, "DEBUGGER_TYPE");
  }

  private void testDeepLink(String link, String extraFlags, String expectedCommand) throws Exception {
    ConsoleView consolePrinter = Mockito.mock(ConsoleView.class);
    IDevice device = Mockito.mock(IDevice.class);
    when(device.getVersion()).thenReturn(new AndroidVersion(AndroidVersion.VersionCodes.S_V2));
    final App app =
      createApp("com.example.mypackage", Collections.emptyList(), Collections.singletonList("com.example.mypackage.MyActivity"));

    myRunConfiguration.setLaunchUrl(link);

    // Note that connectedDevice below is null because `DeepLinkLaunch.State` doesn't use ConnectedDevice.
    myRunConfiguration.launch(app,
                              device,
                              /* connectedDevice=*/ null,
                              getAndroidFacet(myProjectRule.getModule()),
                              extraFlags,
                              false,
                              new NoApksProvider(),
                              consolePrinter,
                              new RunStats(myProjectRule.getProject()));
    verify(device).executeShellCommand(eq(expectedCommand), any(), anyLong(), any());
  }
}
