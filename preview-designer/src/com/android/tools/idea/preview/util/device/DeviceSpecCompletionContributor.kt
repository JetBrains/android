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
package com.android.tools.idea.preview.util.device

import com.android.ide.common.util.enumValueOfOrNull
import com.android.tools.completion.addLookupElement
import com.android.tools.completion.inserthandler.InsertionFormat
import com.android.tools.completion.inserthandler.LiveTemplateFormat
import com.android.tools.idea.configurations.ConfigurationManager
import com.android.tools.idea.preview.util.device.parser.DeviceSpecParam
import com.android.tools.idea.preview.util.device.parser.DeviceSpecPsiFile
import com.android.tools.idea.preview.util.device.parser.DeviceSpecTypes
import com.android.tools.idea.preview.util.device.parser.impl.DeviceSpecSpecImpl
import com.android.tools.idea.preview.util.getSdkDevices
import com.android.tools.preview.config.Cutout
import com.android.tools.preview.config.DEFAULT_DEVICE_ID
import com.android.tools.preview.config.DEVICE_BY_ID_PREFIX
import com.android.tools.preview.config.DEVICE_BY_SPEC_PREFIX
import com.android.tools.preview.config.DimUnit
import com.android.tools.preview.config.KeyboardKind
import com.android.tools.preview.config.Navigation
import com.android.tools.preview.config.Orientation
import com.android.tools.preview.config.PointerPrecision
import com.android.tools.preview.config.Preview.DeviceSpec
import com.android.tools.preview.config.ReferenceDesktopConfig
import com.android.tools.preview.config.ReferenceFoldableConfig
import com.android.tools.preview.config.ReferencePhoneConfig
import com.android.tools.preview.config.ReferenceTabletConfig
import com.android.tools.preview.config.ViewingDistance
import com.android.tools.preview.config.WindowPosture
import com.android.tools.preview.config.getDefaultPreviewDevice
import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionProvider
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.patterns.ElementPattern
import com.intellij.patterns.PatternCondition
import com.intellij.patterns.PlatformPatterns
import com.intellij.patterns.PsiElementPattern
import com.intellij.patterns.StandardPatterns
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiErrorElement
import com.intellij.util.ProcessingContext
import org.jetbrains.kotlin.idea.util.module
import org.jetbrains.kotlin.psi.psiUtil.getChildOfType
import org.jetbrains.kotlin.psi.psiUtil.getChildrenOfType
import org.jetbrains.kotlin.psi.psiUtil.getParentOfType

/** [CompletionContributor] for the [DeviceSpecLanguage] parameters. */
class DeviceSpecCompletionContributor : CompletionContributor() {
  init {
    extend(
      CompletionType.BASIC,
      // Completion for `id:<device_id>`
      PlatformPatterns.psiElement(DeviceSpecTypes.STRING_T)
        .afterLeafSkipping(PlatformPatterns.psiElement(DeviceSpecTypes.COLON), PlatformPatterns.psiElement(DeviceSpecTypes.ID_KEYWORD)),
      SdkDeviceIdProvider,
    )
    extend(
      CompletionType.BASIC,
      // Completion for `parent=<device_id>`
      PlatformPatterns.psiElement(DeviceSpecTypes.STRING_T)
        .afterLeafSkipping(
          PlatformPatterns.psiElement(DeviceSpecTypes.EQUALS),
          PlatformPatterns.psiElement(DeviceSpecTypes.PARENT_KEYWORD),
        ),
      SdkDeviceIdProvider,
    )
    extend(
      CompletionType.BASIC,
      // Completion for `orientation=<portrait/landscape>`
      PlatformPatterns.psiElement(DeviceSpecTypes.STRING_T)
        .afterLeafSkipping(
          PlatformPatterns.psiElement(DeviceSpecTypes.EQUALS),
          PlatformPatterns.psiElement(DeviceSpecTypes.ORIENTATION_KEYWORD),
        ),
      OrientationValueProvider,
    )
    extend(
      CompletionType.BASIC,
      // Completion for `cutout=<none|corner|double|punch_hole|tall>`
      PlatformPatterns.psiElement(DeviceSpecTypes.STRING_T)
        .afterLeafSkipping(
          PlatformPatterns.psiElement(DeviceSpecTypes.EQUALS),
          PlatformPatterns.psiElement(DeviceSpecTypes.CUTOUT_KEYWORD),
        ),
      CutoutValueProvider,
    )
    extend(
      CompletionType.BASIC,
      // Completion for `navigation=<buttons|gesture>`
      PlatformPatterns.psiElement(DeviceSpecTypes.STRING_T)
        .afterLeafSkipping(
          PlatformPatterns.psiElement(DeviceSpecTypes.EQUALS),
          PlatformPatterns.psiElement(DeviceSpecTypes.NAVIGATION_KEYWORD),
        ),
      NavigationValueProvider,
    )
    extend(
      CompletionType.BASIC,
      // Completion for `windowPosture=<flat|tabletop|book>`
      PlatformPatterns.psiElement(DeviceSpecTypes.STRING_T)
        .afterLeafSkipping(
          PlatformPatterns.psiElement(DeviceSpecTypes.EQUALS),
          PlatformPatterns.psiElement(DeviceSpecTypes.WINDOW_POSTURE_KEYWORD),
        ),
      WindowPostureValueProvider,
    )
    extend(
      CompletionType.BASIC,
      // Completion for `pointerPrecision=<coarse|fine|blunt|none>`
      PlatformPatterns.psiElement(DeviceSpecTypes.STRING_T)
        .afterLeafSkipping(
          PlatformPatterns.psiElement(DeviceSpecTypes.EQUALS),
          PlatformPatterns.psiElement(DeviceSpecTypes.POINTER_PRECISION_KEYWORD),
        ),
      PointerPrecisionValueProvider,
    )
    extend(
      CompletionType.BASIC,
      // Completion for `keyboardKind=<virtual|physical|none>`
      PlatformPatterns.psiElement(DeviceSpecTypes.STRING_T)
        .afterLeafSkipping(
          PlatformPatterns.psiElement(DeviceSpecTypes.EQUALS),
          PlatformPatterns.psiElement(DeviceSpecTypes.KEYBOARD_KIND_KEYWORD),
        ),
      KeyboardKindValueProvider,
    )
    extend(
      CompletionType.BASIC,
      // Completion for `hasCamera=<true|false>`
      PlatformPatterns.psiElement(DeviceSpecTypes.STRING_T)
        .afterLeafSkipping(
          PlatformPatterns.psiElement(DeviceSpecTypes.EQUALS),
          PlatformPatterns.psiElement(DeviceSpecTypes.HAS_CAMERA_KEYWORD),
        ),
      BooleanValueProvider,
    )
    extend(
      CompletionType.BASIC,
      // Completion for `hasMicrophone=<true|false>`
      PlatformPatterns.psiElement(DeviceSpecTypes.STRING_T)
        .afterLeafSkipping(
          PlatformPatterns.psiElement(DeviceSpecTypes.EQUALS),
          PlatformPatterns.psiElement(DeviceSpecTypes.HAS_MICROPHONE_KEYWORD),
        ),
      BooleanValueProvider,
    )
    extend(
      CompletionType.BASIC,
      // Completion for `viewingDistance=<near|medium|far>`
      PlatformPatterns.psiElement(DeviceSpecTypes.STRING_T)
        .afterLeafSkipping(
          PlatformPatterns.psiElement(DeviceSpecTypes.EQUALS),
          PlatformPatterns.psiElement(DeviceSpecTypes.VIEWING_DISTANCE_KEYWORD),
        ),
      ViewingDistanceValueProvider,
    )
    extend(
      CompletionType.BASIC,
      // Completion for spec/id prefix.
      PlatformPatterns.psiElement(DeviceSpecTypes.STRING_T) // String token
        // The initial prefix for the device definition is always the first element of the file, and
        // it's always within PsiErrorElement
        // since incomplete statements cannot be parsed into DeviceSpec element, such as: "", "s",
        // "i", "spec", "id". The first valid prefix
        // statement has to end with a ':'. Ie: "spec:", "id:". At that point the completion results
        // would no longer show.
        .withParent(PlatformPatterns.psiElement(PsiErrorElement::class.java).isFirstChild())
        .withSuperParent(2, DeviceSpecPsiFile::class.java),
      DeviceReferenceProvider,
    )
    extend(
      CompletionType.BASIC,
      // Completion for DeviceSpec parameters, a parameter definition may start after a colon
      // character ':' or after a comma ',' following
      // the value of another parameter.
      PlatformPatterns.psiElement(DeviceSpecTypes.STRING_T) // String token
        // Unresolved/incomplete statements are wrapped in a PsiErrorElement.
        .withParent(
          PlatformPatterns.psiElement(PsiErrorElement::class.java)
            .afterLeaf(PlatformPatterns.psiElement(DeviceSpecTypes.COLON).or(PlatformPatterns.psiElement(DeviceSpecTypes.COMMA)))
        )
        .withSuperParent(2, DeviceSpecPsiFile::class.java),
      DeviceSpecParameterProvider,
    )
  }
}

/** Pattern that is successful when the currently captured [PsiElement] is the first element within its parent. */
private fun <T : PsiElement> PsiElementPattern<T, PsiElementPattern.Capture<T>>.isFirstChild() =
  with(
    object : PatternCondition<T>("isFirstChild") {
      override fun accepts(element: T, context: ProcessingContext?): Boolean {
        val parent = element.context ?: return false
        return parent.children.indexOf(element) == 0
      }
    }
  )

/** Supported parameters to autocomplete a custom Device definition with the `spec` prefix when using the DeviceSpec Language. */
private val customSpecParamsToDefaultValues: Map<String, String> by
  lazy(LazyThreadSafetyMode.NONE) {
    mapOf(
      DeviceSpec.PARAMETER_WIDTH to DeviceSpec.DEFAULT_WIDTH_DP.toString(),
      DeviceSpec.PARAMETER_HEIGHT to DeviceSpec.DEFAULT_HEIGHT_DP.toString(),
      DeviceSpec.PARAMETER_DPI to DeviceSpec.DEFAULT_DPI.toString(),
      DeviceSpec.PARAMETER_IS_ROUND to DeviceSpec.DEFAULT_IS_ROUND.toString(),
      DeviceSpec.PARAMETER_CHIN_SIZE to DeviceSpec.DEFAULT_CHIN_SIZE_ZERO.toString(),
      DeviceSpec.PARAMETER_ORIENTATION to DeviceSpec.DEFAULT_ORIENTATION.name,
      DeviceSpec.PARAMETER_CUTOUT to DeviceSpec.DEFAULT_CUTOUT.name,
      DeviceSpec.PARAMETER_NAVIGATION to DeviceSpec.DEFAULT_NAVIGATION.name,
      DeviceSpec.PARAMETER_WINDOW_POSTURE to WindowPosture.flat.name,
      DeviceSpec.PARAMETER_POINTER_PRECISION to PointerPrecision.coarse.name,
      DeviceSpec.PARAMETER_KEYBOARD_KIND to KeyboardKind.virtual.name,
      DeviceSpec.PARAMETER_HAS_CAMERA to true.toString(),
      DeviceSpec.PARAMETER_HAS_MICROPHONE to true.toString(),
      DeviceSpec.PARAMETER_VIEWING_DISTANCE to ViewingDistance.near.name,
    )
  }

/** Supported parameters to autocomplete an existing device definition with the `spec` prefix when using the DeviceSpec Language */
private val parentBasedSpecParamsToDefaultValues: Map<String, String> by
  lazy(LazyThreadSafetyMode.NONE) {
    mapOf(
      DeviceSpec.PARAMETER_PARENT to DEFAULT_DEVICE_ID,
      DeviceSpec.PARAMETER_ORIENTATION to DeviceSpec.DEFAULT_ORIENTATION.name,
      DeviceSpec.PARAMETER_NAVIGATION to DeviceSpec.DEFAULT_NAVIGATION.name,
      DeviceSpec.PARAMETER_WINDOW_POSTURE to WindowPosture.flat.name,
      DeviceSpec.PARAMETER_POINTER_PRECISION to PointerPrecision.coarse.name,
      DeviceSpec.PARAMETER_KEYBOARD_KIND to KeyboardKind.virtual.name,
      DeviceSpec.PARAMETER_HAS_CAMERA to true.toString(),
      DeviceSpec.PARAMETER_HAS_MICROPHONE to true.toString(),
      DeviceSpec.PARAMETER_VIEWING_DISTANCE to ViewingDistance.near.name,
    )
  }

/** All supported parameters compatible with `spec...` when using the DeviceSpec Language. */
private val allSpecParamsToDefaultValues: Map<String, String> by
  lazy(LazyThreadSafetyMode.NONE) {
    mapOf(
      DeviceSpec.PARAMETER_WIDTH to DeviceSpec.DEFAULT_WIDTH_DP.toString(),
      DeviceSpec.PARAMETER_HEIGHT to DeviceSpec.DEFAULT_HEIGHT_DP.toString(),
      DeviceSpec.PARAMETER_DPI to DeviceSpec.DEFAULT_DPI.toString(),
      DeviceSpec.PARAMETER_IS_ROUND to DeviceSpec.DEFAULT_IS_ROUND.toString(),
      DeviceSpec.PARAMETER_CHIN_SIZE to DeviceSpec.DEFAULT_CHIN_SIZE_ZERO.toString(),
      DeviceSpec.PARAMETER_ORIENTATION to DeviceSpec.DEFAULT_ORIENTATION.name,
      DeviceSpec.PARAMETER_PARENT to DEFAULT_DEVICE_ID,
      DeviceSpec.PARAMETER_CUTOUT to DeviceSpec.DEFAULT_CUTOUT.name,
      DeviceSpec.PARAMETER_NAVIGATION to DeviceSpec.DEFAULT_NAVIGATION.name,
      DeviceSpec.PARAMETER_WINDOW_POSTURE to WindowPosture.flat.name,
      DeviceSpec.PARAMETER_POINTER_PRECISION to PointerPrecision.coarse.name,
      DeviceSpec.PARAMETER_KEYBOARD_KIND to KeyboardKind.virtual.name,
      DeviceSpec.PARAMETER_HAS_CAMERA to true.toString(),
      DeviceSpec.PARAMETER_HAS_MICROPHONE to true.toString(),
      DeviceSpec.PARAMETER_VIEWING_DISTANCE to ViewingDistance.near.name,
    )
  }

/**
 * The common parameters of [parentBasedSpecParamsToDefaultValues] and [customSpecParamsToDefaultValues].
 *
 * This help us decide if we can use [allSpecParamsToDefaultValues] when providing parameter completion.
 */
private val commonSpecParams: Set<String> by
  lazy(LazyThreadSafetyMode.NONE) {
    val allParams = allSpecParamsToDefaultValues.keys.toMutableSet()
    allParams.retainAll(parentBasedSpecParamsToDefaultValues.keys)
    allParams.retainAll(customSpecParamsToDefaultValues.keys)
    return@lazy allParams.toSet()
  }

/** A [LiveTemplateFormat] that includes all supported DeviceSpec parameters with their default values. */
private val baseDeviceSpecTemplate: LiveTemplateFormat by lazy {
  val template =
    customSpecParamsToDefaultValues
      .map { entry ->
        val suffix = if (DeviceSpec.isDimensionParameter(entry.key)) DeviceSpec.DEFAULT_UNIT.name else ""

        // param=<default_value>suffix
        entry.key + DeviceSpec.OPERATOR + "<${entry.value}>" + suffix
      }
      .joinToString(DeviceSpec.SEPARATOR.toString())
  LiveTemplateFormat(template)
}

/** Provides completions for the Id of the Devices present in the Sdk. */
private object SdkDeviceIdProvider : CompletionProvider<CompletionParameters>() {
  override fun addCompletions(parameters: CompletionParameters, context: ProcessingContext, result: CompletionResultSet) {
    val module = parameters.position.module ?: return
    val devices = getSdkDevices(module)

    devices.forEach { result.addElement(LookupElementBuilder.create(it.id)) }
  }
}

/**
 * [CompletionProvider] for the device parameter as a whole.
 *
 * This is meant to provide usage examples of the `device` parameter, so it should only provide completions on the first segment of the
 * device definition. Ie: when the user is typing 'id:' or 'spec:'
 */
private object DeviceReferenceProvider : CompletionProvider<CompletionParameters>() {
  override fun addCompletions(parameters: CompletionParameters, context: ProcessingContext, result: CompletionResultSet) {
    val module = parameters.position.module
    val defaultDeviceId = module?.let(ConfigurationManager::getOrCreateInstance)?.getDefaultPreviewDevice()?.id
    defaultDeviceId?.let { result.addLookupElement(lookupString = DEVICE_BY_ID_PREFIX + defaultDeviceId, tailText = " Default Device") }

    val unitName = DeviceSpec.DEFAULT_UNIT.name
    result.addLookupElement(
      lookupString = DEVICE_BY_SPEC_PREFIX,
      tailText = "width=$unitName,height=$unitName,dpi=int,isRound=boolean,chinSize=$unitName,orientation=portrait/landscape",
      format = baseDeviceSpecTemplate,
    )
    result.addLookupElement(lookupString = ReferencePhoneConfig.deviceSpec(), tailText = " Reference Phone")
    result.addLookupElement(lookupString = ReferenceTabletConfig.deviceSpec(), tailText = " Reference Tablet")
    result.addLookupElement(lookupString = ReferenceDesktopConfig.deviceSpec(), tailText = " Reference Desktop")
    result.addLookupElement(lookupString = ReferenceFoldableConfig.deviceSpec(), tailText = " Reference Foldable")
  }
}

/**
 * Provides the remaining parameters for a Device Specification, depending on the intended usage of `spec:...`.
 *
 * In other words, completes the parameters so that either of these declarations can be achieved:
 * - spec:width=...,height=...,dpi=...,isRound=...,chinSize=...,orientation=...
 * - spec:parent=...,orientation=...
 */
private object DeviceSpecParameterProvider : CompletionProvider<CompletionParameters>() {
  override fun addCompletions(parameters: CompletionParameters, context: ProcessingContext, result: CompletionResultSet) {
    val deviceSpecImplElement = parameters.position.getParentOfType<DeviceSpecPsiFile>(false)?.getChildOfType<DeviceSpecSpecImpl>()
    val expectedUnit = deviceSpecImplElement?.getFirstValidUnit() ?: DeviceSpec.DEFAULT_UNIT
    val existingParameters = deviceSpecImplElement?.getChildrenOfType<DeviceSpecParam>()?.map { it.firstChild.text }?.toSet() ?: emptySet()

    val createDimensionParameterFormat: (String) -> InsertionFormat = { defaultValue ->
      LiveTemplateFormat("=<$defaultValue>${expectedUnit.name}")
    }

    val parametersToComplete =
      when {
        existingParameters.isEmpty() || commonSpecParams.containsAll(existingParameters) -> {
          // May use any parameter if it's empty, or all existing correspond to common parameters
          allSpecParamsToDefaultValues
        }
        existingParameters.contains(DeviceSpec.PARAMETER_PARENT) -> {
          // When `parent` is in use, only parent related parameters may be used
          parentBasedSpecParamsToDefaultValues
        }
        else -> {
          // All other cases apply for custom spec only
          customSpecParamsToDefaultValues
        }
      }.toMutableMap()

    // Remove existing parameters
    existingParameters.forEach { parametersToComplete.remove(it) }

    parametersToComplete.forEach {
      if (DeviceSpec.isDimensionParameter(it.key)) {
        // For parameters that take a dimension, use an appropriate InsertionFormat that includes
        // the expected dimension unit.
        result.addLookupElement(lookupString = it.key, format = createDimensionParameterFormat(it.value))
      } else {
        result.addLookupElement(lookupString = it.key, format = LiveTemplateFormat("=<${it.value}>"))
      }
    }
  }
}

/**
 * Provides the possible orientation values for the Orientation parameter.
 *
 * I.e: provides "portrait,landscape" for `orientation=$caret`
 */
private object OrientationValueProvider : CompletionProvider<CompletionParameters>() {
  override fun addCompletions(parameters: CompletionParameters, context: ProcessingContext, result: CompletionResultSet) {
    Orientation.values().forEach { result.addLookupElement(lookupString = it.name) }
  }
}

/**
 * Provides the possible cutout values for the Cutout parameter.
 *
 * I.e: provides "none,corner,double,punch_hole,tall" for `cutout=$caret`
 */
private object CutoutValueProvider : CompletionProvider<CompletionParameters>() {
  override fun addCompletions(parameters: CompletionParameters, context: ProcessingContext, result: CompletionResultSet) {
    Cutout.entries.forEach { result.addLookupElement(lookupString = it.name) }
  }
}

/**
 * Provides the possible navigation values for the Navigation parameter.
 *
 * I.e: provides "buttons,gesture" for `navigation=$caret`
 */
private object NavigationValueProvider : CompletionProvider<CompletionParameters>() {
  override fun addCompletions(parameters: CompletionParameters, context: ProcessingContext, result: CompletionResultSet) {
    Navigation.entries.forEach { result.addLookupElement(lookupString = it.name) }
  }
}

/**
 * Return the first valid dimension unit [DimUnit] used within a [DeviceSpecSpecImpl] element. That same unit is expected to be used in
 * other dimension values.
 */
private fun DeviceSpecSpecImpl.getFirstValidUnit(): DimUnit? {
  getChildrenOfType<DeviceSpecParam>().forEach loop@{ paramElement ->
    when (paramElement.firstChild.text) {
      DeviceSpec.PARAMETER_WIDTH,
      DeviceSpec.PARAMETER_HEIGHT,
      DeviceSpec.PARAMETER_CHIN_SIZE -> {
        enumValueOfOrNull<DimUnit>(paramElement.text.takeLast(2))?.let {
          return it
        }
      }
      else -> {
        return@loop
      }
    }
  }
  return null
}

private infix fun <T> ElementPattern<T>.or(rhs: ElementPattern<T>) = StandardPatterns.or(this, rhs)

private object WindowPostureValueProvider : CompletionProvider<CompletionParameters>() {
  override fun addCompletions(parameters: CompletionParameters, context: ProcessingContext, result: CompletionResultSet) {
    WindowPosture.entries.forEach { result.addLookupElement(lookupString = it.name) }
  }
}

private object PointerPrecisionValueProvider : CompletionProvider<CompletionParameters>() {
  override fun addCompletions(parameters: CompletionParameters, context: ProcessingContext, result: CompletionResultSet) {
    PointerPrecision.entries.forEach { result.addLookupElement(lookupString = it.name) }
  }
}

private object KeyboardKindValueProvider : CompletionProvider<CompletionParameters>() {
  override fun addCompletions(parameters: CompletionParameters, context: ProcessingContext, result: CompletionResultSet) {
    KeyboardKind.entries.forEach { result.addLookupElement(lookupString = it.name) }
  }
}

private object ViewingDistanceValueProvider : CompletionProvider<CompletionParameters>() {
  override fun addCompletions(parameters: CompletionParameters, context: ProcessingContext, result: CompletionResultSet) {
    ViewingDistance.entries.forEach { result.addLookupElement(lookupString = it.name) }
  }
}

private object BooleanValueProvider : CompletionProvider<CompletionParameters>() {
  override fun addCompletions(parameters: CompletionParameters, context: ProcessingContext, result: CompletionResultSet) {
    result.addLookupElement(lookupString = true.toString())
    result.addLookupElement(lookupString = false.toString())
  }
}
