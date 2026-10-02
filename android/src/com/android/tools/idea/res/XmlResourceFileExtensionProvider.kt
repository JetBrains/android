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
package com.android.tools.idea.res

import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.util.io.FileUtilRt
import org.jetbrains.annotations.ApiStatus

/** Supplies additional XML resource extensions. */
@ApiStatus.Experimental
interface XmlResourceFileExtensionProvider {
  /** Extensions have no leading dot and match the file suffix exactly. */
  val extensions: Set<String>

  companion object {
    @JvmField
    val EP_NAME: ExtensionPointName<XmlResourceFileExtensionProvider> =
      ExtensionPointName.create("com.android.tools.idea.res.xmlResourceFileExtension")

    @JvmStatic
    fun isAdditionalXmlFile(fileName: String): Boolean {
      val extension = FileUtilRt.getExtension(fileName)
      return extension.isNotEmpty() && EP_NAME.extensionList.any { extension in it.extensions }
    }
  }
}
