/*
 * Copyright (C) 2022 The Android Open Source Project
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
package com.android.tools.idea.compose.pickers.preview

import com.android.sdklib.devices.Device
import com.android.tools.adtui.model.stdui.EditingErrorCategory
import com.android.tools.idea.compose.ComposeProjectRule
import com.android.tools.idea.compose.PsiComposePreviewElement
import com.android.tools.idea.compose.pickers.base.model.PsiPropertiesModel
import com.android.tools.idea.compose.pickers.base.property.PsiCallParameterPropertyItem
import com.android.tools.idea.compose.pickers.base.property.PsiPropertyItem
import com.android.tools.idea.compose.pickers.base.tracking.ComposePickerTracker
import com.android.tools.idea.compose.pickers.common.tracking.NoOpTracker
import com.android.tools.idea.compose.pickers.preview.enumsupport.FontScale
import com.android.tools.idea.compose.pickers.preview.enumsupport.UiModeWithNightMaskEnumValue
import com.android.tools.idea.compose.pickers.preview.enumsupport.Wallpaper
import com.android.tools.idea.compose.pickers.preview.model.PreviewPickerPropertiesModel
import com.android.tools.idea.compose.preview.AnnotationFilePreviewElementFinder
import com.android.tools.idea.compose.preview.COMPOSABLE_ANNOTATION_FQN
import com.android.tools.idea.compose.preview.PREVIEW_TOOLING_PACKAGE
import com.android.tools.idea.configurations.ConfigurationManager
import com.android.tools.idea.testing.Sdks
import com.android.tools.preview.config.ReferencePhoneConfig
import com.android.tools.property.panel.api.PropertiesModel
import com.android.tools.property.panel.api.PropertiesModelListener
import com.google.wireless.android.sdk.stats.EditorPickerEvent.EditorPickerAction.PreviewPickerModification.PreviewPickerValue
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.runWriteAction
import com.intellij.testFramework.EdtRule
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.RunsInEdt
import com.intellij.testFramework.dispatchAllEventsInIdeEventQueue
import com.intellij.testFramework.runInEdtAndWait
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import kotlinx.coroutines.runBlocking
import org.intellij.lang.annotations.Language
import org.jetbrains.android.compose.stubConfigurationAsLibrary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test

private fun PsiComposePreviewElement.annotationText(): String =
  ReadAction.compute<String, Throwable> { previewElementDefinition?.element?.text ?: "" }

class PreviewPickerTests {

  @get:Rule val projectRule = ComposeProjectRule()

  @get:Rule val edtRule = EdtRule()
  private val fixture
    get() = projectRule.fixture

  private val project
    get() = projectRule.project

  private val module
    get() = projectRule.fixture.module

  @RunsInEdt
  @Test
  fun `the psi model reads the preview annotation correctly`() = runBlocking {
    @Language("kotlin")
    val fileContent =
      """
      import $COMPOSABLE_ANNOTATION_FQN
      import $PREVIEW_TOOLING_PACKAGE.Preview

      @Composable
      @Preview
      fun PreviewNoParameters() {
      }

      @Composable
      @Preview("named")
      fun PreviewWithName() {
      }

      @Composable
      @Preview
      fun PreviewParameters() {
      }

      private const val nameFromConst = "Name from Const"

      @Composable
      @Preview(nameFromConst)
      fun PreviewWithNameFromConst() {
      }
    """
        .trimIndent()

    val file = fixture.configureByText("Test.kt", fileContent)
    val previews = AnnotationFilePreviewElementFinder.findPreviewElements(fixture.project, file.virtualFile).toList()
    ReadAction.run<Throwable> {
      previews[0].also { noParametersPreview ->
        val parsed =
          PreviewPickerPropertiesModel.fromPreviewElement(project, module, noParametersPreview.previewElementDefinition, NoOpTracker)
        assertNotNull(parsed.properties["", "name"])
        assertNull(parsed.properties.getOrNull("", "name2"))
      }
      previews[1].also { namedPreview ->
        val parsed = PreviewPickerPropertiesModel.fromPreviewElement(project, module, namedPreview.previewElementDefinition, NoOpTracker)
        assertEquals("named", parsed.properties["", "name"].value)
      }
      previews[3].also { namedPreviewFromConst ->
        val parsed =
          PreviewPickerPropertiesModel.fromPreviewElement(project, module, namedPreviewFromConst.previewElementDefinition, NoOpTracker)
        assertEquals("Name from Const", parsed.properties["", "name"].value)
      }
    }
  }

  @Test
  fun `updating model updates the psi correctly`() = runBlocking {
    Sdks.addLatestAndroidSdk(fixture.projectDisposable, module)

    @Language("kotlin")
    val annotationWithParameters =
      """
      import $COMPOSABLE_ANNOTATION_FQN
      import $PREVIEW_TOOLING_PACKAGE.Preview

      @Composable
      @Preview(name = "Test")
      fun PreviewNoParameters() {
      }
      """
        .trimIndent()

    assertUpdatingModelUpdatesPsiCorrectly(annotationWithParameters)

    @Language("kotlin")
    val emptyAnnotation =
      """
      import $COMPOSABLE_ANNOTATION_FQN
      import $PREVIEW_TOOLING_PACKAGE.Preview

      @Composable
      @Preview
      fun PreviewNoParameters() {
      }
      """
        .trimIndent()

    assertUpdatingModelUpdatesPsiCorrectly(emptyAnnotation)

    // Avoid duplicate `()` if parentheses already exist but are empty, e.g. `@Preview()`.
    val emptyAnnotationWithParentheses =
      """
      import $COMPOSABLE_ANNOTATION_FQN
      import $PREVIEW_TOOLING_PACKAGE.Preview

      @Composable
      @Preview()
      fun PreviewNoParameters() {
      }
      """
        .trimIndent()

    assertUpdatingModelUpdatesPsiCorrectly(emptyAnnotationWithParentheses)

    // Case when we have spaces within the parentheses
    @Language("kotlin")
    val emptyAnnotationWithWhitespaceInParentheses =
      """
      import $COMPOSABLE_ANNOTATION_FQN
      import $PREVIEW_TOOLING_PACKAGE.Preview

      @Composable
      @Preview(   )
      fun PreviewNoParameters() {
      }
      """
        .trimIndent()

    assertUpdatingModelUpdatesPsiCorrectly(emptyAnnotationWithWhitespaceInParentheses)
  }

  @Test
  fun `updating empty parentheses annotation does not add duplicate parentheses`() = runBlocking {
    // Start with an annotation that already has empty parentheses @Preview() (b/414544459)
    @Language("kotlin")
    val emptyParenthesesPreviewContent =
      """
      import $COMPOSABLE_ANNOTATION_FQN
      import $PREVIEW_TOOLING_PACKAGE.Preview

      @Composable
      @Preview()
      fun PreviewWithEmptyParentheses() {
      }
      """
        .trimIndent()

    val propertiesModel = getFirstModel(emptyParenthesesPreviewContent)
    val previewElement =
      AnnotationFilePreviewElementFinder.findPreviewElements(
          fixture.project,
          fixture.findFileInTempDir("Test.kt"),
        )
        .first()

    // Setting "name" triggers PsiCallParameterPropertyItem.writeNewValue it must reuse the existing "()" rather than appending a second
    // "()".
    runModificationInEdtWaitAndDispatch {
      propertiesModel.properties["", "name"].value = "MyPreview"
    }
    assertEquals("@Preview(name = \"MyPreview\")", previewElement.annotationText())

    // Clear the parameters by setting "name" to null it should delete the now-empty KtValueArgumentList "()" from the PSI tree.
    runModificationInEdtWaitAndDispatch {
      propertiesModel.properties["", "name"].value = null
    }
    assertEquals("@Preview", previewElement.annotationText())

    // Re-add the parameter now that @Preview has no parentheses by setting "name" again triggers KtCallElement.addNewValueArgument when
    // valueArgumentList == null.
    runModificationInEdtWaitAndDispatch {
      propertiesModel.properties["", "name"].value = "MyPreview"
    }
    assertEquals("@Preview(name = \"MyPreview\")", previewElement.annotationText())
  }

  @Test
  fun `supported parameters displayed correctly`() = runBlocking {
    @Language("kotlin")
    val fileContent =
      """
      import $COMPOSABLE_ANNOTATION_FQN
      import $PREVIEW_TOOLING_PACKAGE.Preview

      @Composable
      @Preview(name = "Test", fontScale = 1.2f, backgroundColor = 4294901760)
      fun PreviewWithParemeters() {
      }
    """
        .trimIndent()

    val model = getFirstModel(fileContent)
    assertNotNull(model.properties["", "backgroundColor"].colorButton)
    assertEquals("1.2", runReadAction { model.properties["", "fontScale"].value })
    assertEquals("0xFFFF0000", runReadAction { model.properties["", "backgroundColor"].value })

    runModificationInEdtWaitAndDispatch {
      model.properties["", "fontScale"].value = "0.5"
      model.properties["", "backgroundColor"].value = "0x00FF00"
    }
    assertEquals("0.5", runReadAction { model.properties["", "fontScale"].value })
    assertEquals("0x0000FF00", runReadAction { model.properties["", "backgroundColor"].value })
  }

  @Test
  fun `preview default values`() = runBlocking {
    @Language("kotlin")
    val fileContent =
      """
      import $COMPOSABLE_ANNOTATION_FQN
      import $PREVIEW_TOOLING_PACKAGE.Preview

      @Composable
      @Preview(name = "Test")
      fun PreviewNoParameters() {
      }
    """
        .trimIndent()

    Sdks.addLatestAndroidSdk(fixture.projectDisposable, module)
    val model = getFirstModel(fileContent)
    assertEquals(1.0f, model.properties["", "fontScale"].defaultValue!!.toFloat(), 0f)
    assertEquals("false", model.properties["", "showBackground"].defaultValue)
    assertEquals("false", model.properties["", "showSystemUi"].defaultValue)
    assertEquals("Default (en-US)", model.properties["", "locale"].defaultValue)
    assertTrue(model.properties["", "apiLevel"].defaultValue!!.toInt() > 0)

    // Note that uiMode and device, are displayed through a ComboBox option and don't actually
    // display these values
    assertEquals("Undefined", model.properties["", "uiMode"].defaultValue)
    assertEquals("Default", model.properties["", "Device"].defaultValue)

    // Hardware properties
    assertEquals("1080", model.properties["", "Width"].defaultValue)
    assertEquals("2340", model.properties["", "Height"].defaultValue)
    assertEquals("px", model.properties["", "DimensionUnit"].defaultValue)
    assertEquals("portrait", model.properties["", "Orientation"].defaultValue)
    assertEquals("440", model.properties["", "Density"].defaultValue)
    assertEquals("false", model.properties["", "IsRound"].defaultValue)
    assertEquals("0", model.properties["", "ChinSize"].defaultValue)
    assertEquals("None", model.properties["", "wallpaper"].defaultValue)

    // We hide the default value of some values when the value's behavior is undefined
    assertEquals(null, model.properties["", "widthDp"].defaultValue)
    assertEquals(null, model.properties["", "heightDp"].defaultValue)
    // We don't take the library's default value for color
    assertEquals(null, model.properties["", "backgroundColor"].defaultValue)
  }

  @Test
  fun `switching dimension unit from px to dp and back to px preserves pixel dimensions`() = runBlocking {
    @Language("kotlin")
    val fileContent =
      """
      import $COMPOSABLE_ANNOTATION_FQN
      import $PREVIEW_TOOLING_PACKAGE.Preview

      @Composable
      @Preview(name = "Test")
      fun PreviewNoParameters() {
      }
    """
        .trimIndent()

    Sdks.addLatestAndroidSdk(fixture.projectDisposable, module)
    val model = getFirstModel(fileContent)

    // Verify initial default pixel dimensions (pixel_5: 1080 x 2340 px at 440 dpi).
    runInEdtAndWait {
      assertEquals("1080", model.properties["", "Width"].value)
      assertEquals("2340", model.properties["", "Height"].value)
    }

    // Switch DimensionUnit from px to dp.
    runModificationInEdtWaitAndDispatch { model.properties["", "DimensionUnit"].value = "dp" }
    runInEdtAndWait {
      assertEquals("392.7", model.properties["", "Width"].value)
      assertEquals("850.9", model.properties["", "Height"].value)
    }

    // Switch DimensionUnit back from dp to px.
    runModificationInEdtWaitAndDispatch { model.properties["", "DimensionUnit"].value = "px" }
    runInEdtAndWait {
      assertEquals("1080", model.properties["", "Width"].value)
      assertEquals("2340", model.properties["", "Height"].value)
    }
  }

  @Test
  fun fontScaleEditing() = runBlocking {
    @Language("kotlin")
    val fileContent =
      """
      import $COMPOSABLE_ANNOTATION_FQN
      import $PREVIEW_TOOLING_PACKAGE.Preview

      @Composable
      @Preview
      fun PreviewNoParameters() {
      }
      """
        .trimIndent()

    val model = getFirstModel(fileContent)
    val preview = AnnotationFilePreviewElementFinder.findPreviewElements(fixture.project, fixture.findFileInTempDir("Test.kt")).first()

    fun checkFontScaleChange(newValue: String, expectedPropertyValue: String) {
      val expectedTextValue = expectedPropertyValue + 'f'

      // When writing into model.properties is an operation that triggers [PsiCallParameterPropertyItem.runModification], this operation
      // runs a WriteAction that runs in EDT
      runModificationInEdtWaitAndDispatch { model.properties["", "fontScale"].value = newValue }
      assertEquals(expectedPropertyValue, model.properties["", "fontScale"].value)
      assertEquals("@Preview(fontScale = $expectedTextValue)", preview.annotationText())
    }

    checkFontScaleChange("1", "1.0")
    checkFontScaleChange("2.", "2.0")
    checkFontScaleChange("3.01", "3.01")
    checkFontScaleChange("4.0f", "4.0")
    checkFontScaleChange("5.0d", "5.0")
    checkFontScaleChange("6f", "6.0")
    checkFontScaleChange("7d", "7.0")
    checkFontScaleChange("8.f", "8.0")
  }

  @Test
  fun fontScaleValidation() = runBlocking {
    @Language("kotlin")
    val fileContent =
      """
      import $COMPOSABLE_ANNOTATION_FQN
      import $PREVIEW_TOOLING_PACKAGE.Preview

      @Composable
      @Preview
      fun PreviewNoParameters() {
      }
      """
        .trimIndent()

    val model = getFirstModel(fileContent)
    val fontScaleProperty = model.properties["", "fontScale"]

    fun assertValidationError(value: String) {
      val result = fontScaleProperty.editingSupport.validation(value)
      assertEquals(EditingErrorCategory.ERROR, result.first)
    }

    assertValidationError("123456789012345678901234567890")
    assertValidationError("11")
    assertValidationError("Infinity")
    assertValidationError("NaN")
  }

  @Test
  fun fontScaleEnumValues() {
    val fontScaleValues = FontScale.entries
    assertEquals(7, fontScaleValues.size)
    assertEquals("100% (1.0f)", fontScaleValues[0].display)
    assertEquals("1.0f", fontScaleValues[0].value)
    assertEquals("85% (0.85f)", fontScaleValues[1].display)
    assertEquals("0.85f", fontScaleValues[1].value)
    assertEquals("115% (1.15f)", fontScaleValues[2].display)
    assertEquals("1.15f", fontScaleValues[2].value)
    assertEquals("130% (1.3f)", fontScaleValues[3].display)
    assertEquals("1.3f", fontScaleValues[3].value)
    assertEquals("150% (1.5f)", fontScaleValues[4].display)
    assertEquals("1.5f", fontScaleValues[4].value)
    assertEquals("180% (1.8f)", fontScaleValues[5].display)
    assertEquals("1.8f", fontScaleValues[5].value)
    assertEquals("200% (2.0f)", fontScaleValues[6].display)
    assertEquals("2.0f", fontScaleValues[6].value)
  }

  @Test
  fun testUiModeImports() {
    runBlocking<Unit> {
      @Language("kotlin")
      val fileContent =
        """
        import $COMPOSABLE_ANNOTATION_FQN
        import $PREVIEW_TOOLING_PACKAGE.Preview
  
        @Composable
        @Preview
        fun Preview() {
        }
        """
          .trimIndent()

      fixture.stubConfigurationAsLibrary()
      val model = getFirstModel(fileContent)

      val uiModeProperty = model.properties["", "uiMode"]
      val nightModeOption = UiModeWithNightMaskEnumValue.NormalNightEnumValue
      val notNightOption = UiModeWithNightMaskEnumValue.NormalNotNightEnumValue

      runModificationInEdtWaitAndDispatch { notNightOption.select(uiModeProperty, {}) }
      assertEquals(
        """
        import android.content.res.Configuration
        import androidx.compose.runtime.Composable
        import androidx.compose.ui.tooling.preview.Preview

        @Composable
        @Preview(uiMode = Configuration.UI_MODE_TYPE_NORMAL)
        fun Preview() {
        }
        """
          .trimIndent(),
        fixture.file.text,
      )

      runModificationInEdtWaitAndDispatch { nightModeOption.select(uiModeProperty, {}) }
      assertEquals(
        """
        import android.content.res.Configuration
        import androidx.compose.runtime.Composable
        import androidx.compose.ui.tooling.preview.Preview

        @Composable
        @Preview(uiMode = Configuration.UI_MODE_NIGHT_YES or Configuration.UI_MODE_TYPE_NORMAL)
        fun Preview() {
        }
        """
          .trimIndent(),
        fixture.file.text,
      )
    }
  }

  @Test
  fun testWallpaperImports() {
    runBlocking {
      @Language("kotlin")
      val fileContent =
        """
        import $COMPOSABLE_ANNOTATION_FQN
        import $PREVIEW_TOOLING_PACKAGE.Preview
  
        @Composable
        @Preview
        fun Preview() {
        }
        """
          .trimIndent()

      val model = getFirstModel(fileContent)
      runModificationInEdtWaitAndDispatch { Wallpaper.BLUE.select(model.properties["", "wallpaper"], {}) }
      assertEquals(
        """
        import androidx.compose.runtime.Composable
        import androidx.compose.ui.tooling.preview.Preview
        import androidx.compose.ui.tooling.preview.Wallpapers

        @Composable
        @Preview(wallpaper = Wallpapers.BLUE_DOMINATED_EXAMPLE)
        fun Preview() {
        }
        """
          .trimIndent(),
        fixture.file.text,
      )
    }
  }

  @Test
  fun showBackgroundEditing() = runBlocking {
    @Language("kotlin")
    val fileContent =
      """
      import $COMPOSABLE_ANNOTATION_FQN
      import $PREVIEW_TOOLING_PACKAGE.Preview

      @Composable
      @Preview
      fun PreviewNoParameters() {
      }
      """
        .trimIndent()

    val model = getFirstModel(fileContent)
    val preview = AnnotationFilePreviewElementFinder.findPreviewElements(fixture.project, fixture.findFileInTempDir("Test.kt")).first()

    // When the parameter is not present, BooleanPsiCallParameter will assign "false" instead of "null"
    assertEquals("false", model.properties["", "showBackground"].value)
    assertEquals("false", model.properties["", "showSystemUi"].value)

    fun checkShowBackgroundChange(newValue: String?, expectedPropertyValue: String?) {
      runModificationInEdtWaitAndDispatch { model.properties["", "showBackground"].value = newValue }
      assertEquals(expectedPropertyValue, model.properties["", "showBackground"].value)
      assertEquals("@Preview(showBackground = $expectedPropertyValue)", preview.annotationText())
    }

    fun checkShowBackgroundEmptyChange(newValue: String?, expectedPropertyValue: String?) {
      runModificationInEdtWaitAndDispatch { model.properties["", "showBackground"].value = newValue }
      assertEquals(expectedPropertyValue, model.properties["", "showBackground"].value)
      assertEquals("@Preview", preview.annotationText())
    }

    checkShowBackgroundChange("true", "true")
    checkShowBackgroundEmptyChange(null, null)
    checkShowBackgroundChange("false", "false")
    checkShowBackgroundEmptyChange("", null)
  }

  @Test
  fun `original order is preserved`() = runBlocking {
    @Language("kotlin")
    val fileContent =
      """
      import $COMPOSABLE_ANNOTATION_FQN
      import $PREVIEW_TOOLING_PACKAGE.Preview

      @Composable
      @Preview(fontScale = 1.0f, name = "MyPreview", apiLevel = 1)
      fun PreviewWithParameters() {
      }
      """
        .trimIndent()

    val model = getFirstModel(fileContent)

    val properties = model.properties.values.iterator()
    assertEquals("name", properties.next().name)
    assertEquals("group", properties.next().name)
    assertEquals("apiLevel", properties.next().name)
    assertEquals("widthDp", properties.next().name)
    assertEquals("heightDp", properties.next().name)
    assertEquals("locale", properties.next().name)
    assertEquals("fontScale", properties.next().name)
    assertEquals("showSystemUi", properties.next().name)
  }

  @Test
  fun testDevicePropertiesTracked() {
    val (testTracker, model) = simpleTrackingTestSetup()

    runModificationInEdtWaitAndDispatch {
      model.properties["", "Device"].value = "hello world"

      model.properties["", "Orientation"].value = "portrait"
      model.properties["", "Orientation"].value = "landscape"
      model.properties["", "Orientation"].value = "bad input"

      model.properties["", "Density"].value = "480" // XXHIGH
      model.properties["", "Density"].value = "470" // Close to XXHIGH
      model.properties["", "Density"].value = "320" // XHIGH
      model.properties["", "Density"].value = "10000" // Extremely high (XXXHIGH is closest)
      model.properties["", "Density"].value = "bad input"

      model.properties["", "DimensionUnit"].value = "dp"
      model.properties["", "DimensionUnit"].value = "px"
      model.properties["", "DimensionUnit"].value = "bad input"

      model.properties["", "Width"].value = "100"
      model.properties["", "Height"].value = "200"
    }

    assertEquals(14, testTracker.valuesRegistered.size)
    var index = 0
    // Device
    assertEquals(PreviewPickerValue.UNSUPPORTED_OR_OPEN_ENDED, testTracker.valuesRegistered[index++])

    // Orientation
    assertEquals(PreviewPickerValue.ORIENTATION_PORTRAIT, testTracker.valuesRegistered[index++])
    assertEquals(PreviewPickerValue.ORIENTATION_LANDSCAPE, testTracker.valuesRegistered[index++])
    assertEquals(PreviewPickerValue.UNKNOWN_PREVIEW_PICKER_VALUE, testTracker.valuesRegistered[index++])

    // Density
    assertEquals(PreviewPickerValue.DENSITY_XX_HIGH, testTracker.valuesRegistered[index++])
    assertEquals(PreviewPickerValue.DENSITY_XX_HIGH, testTracker.valuesRegistered[index++])
    assertEquals(PreviewPickerValue.DENSITY_X_HIGH, testTracker.valuesRegistered[index++])
    assertEquals(PreviewPickerValue.DENSITY_XXX_HIGH, testTracker.valuesRegistered[index++])
    assertEquals(PreviewPickerValue.UNKNOWN_PREVIEW_PICKER_VALUE, testTracker.valuesRegistered[index++])

    // DimensionUnit
    assertEquals(PreviewPickerValue.UNIT_DP, testTracker.valuesRegistered[index++])
    assertEquals(PreviewPickerValue.UNIT_PIXELS, testTracker.valuesRegistered[index++])
    assertEquals(PreviewPickerValue.UNKNOWN_PREVIEW_PICKER_VALUE, testTracker.valuesRegistered[index++])

    // Width/Height
    assertEquals(PreviewPickerValue.UNSUPPORTED_OR_OPEN_ENDED, testTracker.valuesRegistered[index++])
    assertEquals(PreviewPickerValue.UNSUPPORTED_OR_OPEN_ENDED, testTracker.valuesRegistered[index])
  }

  @Test
  fun testTrackedValuesOfUiModeOptions() {
    val (testTracker, model) = simpleTrackingTestSetup()

    val uiModeProperty = model.properties["", "uiMode"]

    val nightModeOption = UiModeWithNightMaskEnumValue.NormalNightEnumValue
    val notNightOption = UiModeWithNightMaskEnumValue.NormalNotNightEnumValue

    // The Night/NotNight is not explicitly set
    val nightModeUndefined = UiModeWithNightMaskEnumValue.UndefinedEnumValue
    runModificationInEdtWaitAndDispatch {
      nightModeOption.select(uiModeProperty, {})
      notNightOption.select(uiModeProperty, {})
      nightModeUndefined.select(uiModeProperty, {})
    }

    // Only 2 registered as undefined will not be set, instead property will be removed
    assertEquals(2, testTracker.valuesRegistered.size)
    assertEquals(PreviewPickerValue.UI_MODE_NIGHT, testTracker.valuesRegistered[0])
    assertEquals(PreviewPickerValue.UI_MODE_NOT_NIGHT, testTracker.valuesRegistered[1])
  }

  @Test
  fun testDeviceTrackedPerModification() {
    // We need the sdk to be able to figure out devices set by ID, including the initial/default
    // device
    Sdks.addLatestAndroidSdk(projectRule.fixture.projectDisposable, module)
    val (testTracker, model) = simpleTrackingTestSetup()

    // Modifications under default device
    runModificationInEdtWaitAndDispatch {
      model.properties["", "name"].value = "my name 1"
      model.properties["", "Device"].value = "id:pixel"
    }
    // Modifications under pixel device
    runModificationInEdtWaitAndDispatch {
      model.properties["", "name"].value = "my name 2"
      model.properties["", "Device"].value = ReferencePhoneConfig.deviceSpec()
    }
    // Modifications under Reference Phone device
    runModificationInEdtWaitAndDispatch { model.properties["", "name"].value = "my name 3" }
    assertEquals(5, testTracker.devicesRegistered.size)
    assertEquals("pixel_5", testTracker.devicesRegistered[0]!!.id) // Default device
    assertEquals("pixel_5", testTracker.devicesRegistered[1]!!.id)
    assertEquals("pixel", testTracker.devicesRegistered[2]!!.id) // Pixel
    assertEquals("pixel", testTracker.devicesRegistered[3]!!.id)
    assertEquals("Custom", testTracker.devicesRegistered[4]!!.displayName) // Reference Phone Device
  }

  @RunsInEdt
  @Test
  fun `check that writeNewValue does not throw a ProhibitedAnalysisException`() = runBlocking {
    @Language("kotlin")
    val fileContent =
      """
        import $COMPOSABLE_ANNOTATION_FQN
        import $PREVIEW_TOOLING_PACKAGE.Preview

        @Composable
        @Preview
        fun PreviewWithoutParameters() {
        }
        """
        .trimIndent()
    val model = getFirstModel(fileContent)

    val property = model.properties.values.find { it.name == "showSystemUi" } as PsiCallParameterPropertyItem

    model.addListener(FakePropertiesRefreshListener())

    // Test fails if this call throws a ProhibitedAnalysisException.
    property.writeNewValue("true", true, PreviewPickerValue.UNSUPPORTED_OR_OPEN_ENDED)
  }

  @RunsInEdt
  @Test
  fun `test K2 crash if analyze is called into a write action`() {
    runBlocking {
      @Language("kotlin")
      val fileContent =
        """
        import $COMPOSABLE_ANNOTATION_FQN
        import $PREVIEW_TOOLING_PACKAGE.Preview

        @Composable
        @Preview
        fun PreviewWithoutParameters() {
        }
        """
          .trimIndent()
      val model = getFirstModel(fileContent)

      val property = model.properties.values.find { it.name == "showSystemUi" } as PsiCallParameterPropertyItem

      model.addListener(FakePropertiesRefreshListener())

      runWriteAction {
        // Should not throw ProhibitedAnalysisException
        property.writeNewValue("true", true, PreviewPickerValue.UNSUPPORTED_OR_OPEN_ENDED)
      }
    }
  }

  @RunsInEdt
  @Test
  fun `check that deleteParameter does not throw a ProhibitedAnalysisException`() = runBlocking {
    @Language("kotlin")
    val fileContent =
      """
        import $COMPOSABLE_ANNOTATION_FQN
        import $PREVIEW_TOOLING_PACKAGE.Preview

        @Composable
        @Preview(
            name = "old-preview-name",
            showSystemUi = true,
            showBackground = true,
            device = "id:medium_phone"
        )
        fun PreviewWithParameters() {
        }
        """
        .trimIndent()
    val model = getFirstModel(fileContent)

    val property = model.properties.values.find { it.name == "name" } as PsiCallParameterPropertyItem

    model.addListener(FakePropertiesRefreshListener())

    // Test fails if this call throws a ProhibitedAnalysisException.
    assertEquals("old-preview-name", property.value)
    property.deleteParameter()
  }

  @RunsInEdt
  @Test
  fun `test K2 crash if analyze is called into a delete parameter`() {
    runBlocking {
      @Language("kotlin")
      val fileContent =
        """
          import $COMPOSABLE_ANNOTATION_FQN
          import $PREVIEW_TOOLING_PACKAGE.Preview
  
          @Composable
          @Preview(
              name = "old-preview-name",
              showSystemUi = true,
              showBackground = true,
              device = "id:medium_phone"
          )
          fun PreviewWithParameters() {
          }
          """
          .trimIndent()
      val model = getFirstModel(fileContent)

      val property = model.properties.values.find { it.name == "showSystemUi" } as PsiCallParameterPropertyItem

      model.addListener(FakePropertiesRefreshListener())

      runWriteAction {
        // Should not throw ProhibitedAnalysisException
        property.deleteParameter()
      }
    }
  }

  // Verifies two things at once:
  // (a) reading the value from a pooled thread that holds no read action must not crash with
  //     "Read access is allowed from inside read-action only" — off the EDT the getter touches PSI /
  //     calls analyze() and must establish its own read action (on the EDT reads are implicitly
  //     permitted, so the problem is hidden there);
  // (b) a value containing special characters (commas, spaces, '!', '@') round-trips intact through
  //     write -> analyze/tryEvaluateConstantAsText -> read.
  @Test
  fun `reading a property value does not require the caller to hold a read action`() {
    @Language("kotlin")
    val fileContent =
      """
        import $COMPOSABLE_ANNOTATION_FQN
        import $PREVIEW_TOOLING_PACKAGE.Preview

        @Composable
        @Preview(name = "Test")
        fun PreviewWithParameters() {
        }
        """
        .trimIndent()
    val specialValue = "a, b! @c"
    lateinit var property: PsiCallParameterPropertyItem
    // Set up the model and write the value on the EDT (fixture setup and write actions require it).
    ApplicationManager.getApplication().invokeAndWait {
      runBlocking {
        val model = getFirstModel(fileContent)
        property = model.properties.values.find { it.name == "name" } as PsiCallParameterPropertyItem
        property.value = specialValue
      }
    }

    // Reading from a pooled thread (no read action) must not throw: the getter has to establish its
    // own read action.
    val readBack = ApplicationManager.getApplication().executeOnPooledThread(Callable { property.value }).get()
    assertEquals(specialValue, readBack)
  }

  private suspend fun assertUpdatingModelUpdatesPsiCorrectly(fileContent: String) {
    val file = fixture.configureByText("Test.kt", fileContent)
    val noParametersPreview = AnnotationFilePreviewElementFinder.findPreviewElements(fixture.project, file.virtualFile).first()
    val model =
      ReadAction.compute<PsiPropertiesModel, Throwable> {
        PreviewPickerPropertiesModel.fromPreviewElement(project, module, noParametersPreview.previewElementDefinition, NoOpTracker)
      }
    var expectedModificationsCountdown = 3
    model.addListener(
      object : PropertiesModelListener<PsiPropertyItem> {
        override fun propertyValuesChanged(model: PropertiesModel<PsiPropertyItem>, childElementChanges: Boolean) {
          expectedModificationsCountdown--
        }
      }
    )

    runModificationInEdtWaitAndDispatch {
      model.properties["", "name"].value = "NoHello"
      // Try to override our previous write. Only the last one should persist
      model.properties["", "name"].value = "Hello"

      // Clear values
      model.properties["", "group"].value = null
      model.properties["", "widthDp"].value = "    " // Blank value is the same as null value
      model.properties["", "Device"].value = null
    }
    assertEquals("@Preview(name = \"Hello\")", noParametersPreview.annotationText())

    runModificationInEdtWaitAndDispatch {
      model.properties["", "name"].value = null
      try {
        model.properties["", "notexists"].value = "3"
        fail("Nonexistent property should throw NoSuchElementException")
      } catch (expected: NoSuchElementException) {}
    }

    // Verify final values on model
    assertNull(model.properties["", "name"].value)
    assertNull(model.properties["", "group"].value)
    assertNull(model.properties["", "widthDp"].value)
    // Verify final state of file
    assertEquals("@Preview", noParametersPreview.annotationText())
    // Verify that every modification (setting, overwriting and deleting values) triggered the
    // listener
    assertEquals(0, expectedModificationsCountdown)
  }

  @RunsInEdt
  @Test
  fun testAsyncValueEvaluation() = runBlocking {
    @Language("kotlin")
    val fileContent =
      """
      import $COMPOSABLE_ANNOTATION_FQN
      import $PREVIEW_TOOLING_PACKAGE.Preview

      private const val myName = "Async Name"

      @Composable
      @Preview(name = myName)
      fun Preview() {
      }
    """
        .trimIndent()
    val model = getFirstModel(fileContent) as PreviewPickerPropertiesModel
    val property = model.properties["", "name"] as PsiCallParameterPropertyItem

    // Reset cache to force async evaluation.
    // We use reflection because these fields are private/protected and intended for internal use,
    // but we need to manipulate them to test the async fallback path specifically.
    val fieldCachedValue = PsiCallParameterPropertyItem::class.java.getDeclaredField("cachedValue").apply { isAccessible = true }
    val fieldIsCachedValueValid =
      PsiCallParameterPropertyItem::class.java.getDeclaredField("isCachedValueValid").apply { isAccessible = true }

    fieldCachedValue.set(property, null)
    fieldIsCachedValueValid.set(property, false)

    val future = CompletableFuture<Unit>()
    model.addListener(
      object : PropertiesModelListener<PsiPropertyItem> {
        override fun propertyValuesChanged(model: PropertiesModel<PsiPropertyItem>, childElementChanges: Boolean) {
          future.complete(Unit)
        }
      }
    )

    // On EDT, first access should return null and trigger async update
    assertNull(property.value)

    PlatformTestUtil.waitForFuture(future, 5000)

    assertEquals("Async Name", property.value)
  }

  private fun simpleTrackingTestSetup(): Pair<TestTracker, PsiPropertiesModel> {
    @Language("kotlin")
    val fileContent =
      """
      import $COMPOSABLE_ANNOTATION_FQN
      import $PREVIEW_TOOLING_PACKAGE.Preview

      @Composable
      @Preview(name = "Test")
      fun PreviewNoParameters() {
      }
    """
        .trimIndent()
    val testTracker = TestTracker()
    val model = runBlocking { getFirstModel(fileContent, testTracker) }
    return Pair(testTracker, model)
  }

  private suspend fun getFirstModel(fileContent: String, tracker: ComposePickerTracker = NoOpTracker): PsiPropertiesModel {
    val file = fixture.configureByText("Test.kt", fileContent)
    val preview = AnnotationFilePreviewElementFinder.findPreviewElements(fixture.project, file.virtualFile).first()
    ConfigurationManager.getOrCreateInstance(module)
    return ReadAction.compute<PsiPropertiesModel, Throwable> {
      PreviewPickerPropertiesModel.fromPreviewElement(project, module, preview.previewElementDefinition, tracker)
    }
  }

  /**
   * Executes the given [modification] on the EDT and waits for all events to be dispatched.
   *
   * This is necessary because `PsiCallParameterPropertyItem.runModification` uses `invokeLater` to schedule a `WriteAction`. By dispatching
   * all events, we ensure that the modification is applied before the test continues.
   *
   * When doing a writing operation in this test you should wrap such change into this function before an assertion or the test will fail.
   */
  private fun runModificationInEdtWaitAndDispatch(modification: () -> Unit) {
    runInEdtAndWait {
      modification()
      dispatchAllEventsInIdeEventQueue()
    }
  }
}

private class TestTracker : ComposePickerTracker {
  val valuesRegistered = mutableListOf<PreviewPickerValue>()
  val devicesRegistered = mutableListOf<Device?>()

  override fun registerModification(name: String, value: PreviewPickerValue, device: Device?) {
    valuesRegistered.add(value)
    devicesRegistered.add(device)
  }

  override fun pickerShown() {} // Not tested

  override fun pickerClosed() {} // Not tested

  override fun logUsageData() {} // Not tested
}

/**
 * This listener is going through all the properties and reads their values. However, whenever to read a property value we call
 * PsiCallParameterPropertyItem.value. Whenever we get [PsiCallParameterPropertyItem.value] the [analyze] function is called. Because it is
 * forbidden to call a write action within an [analyze] a ProhibitedAnalysisException is thrown.
 */
private class FakePropertiesRefreshListener : PropertiesModelListener<PsiPropertyItem> {

  override fun propertyValuesChanged(model: PropertiesModel<PsiPropertyItem>, childElementChanges: Boolean) {
    // We simulate a refresh of all the properties, getting their values to trigger analyze()
    model.properties.values.forEach { it.value }
  }
}
