// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
// JetBrains patch (RIDER-140168): Extension point for additional XML resource file extensions (e.g. .axml).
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
