// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.android.tools.idea.lang.rs

import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.impl.FileTypeOverrider
import com.intellij.openapi.vfs.VirtualFile

/**
 * `*.rs` is also Rust, so a `*.rs` file is RenderScript only in a RenderScript source folder.
 *
 * The folder is recognised by the Gradle convention `src/<source set>/rs`, not by the project's `renderscriptDirectories`:
 * the platform asks the overrider about every file and gives it no project, so the check cannot reach the project model.
 * Rust files stay Rust: the `src` ancestor nearest to the file decides,
 * and a folder with `Cargo.toml` from the file up to the parent of that `src` rejects the match.
 */
internal class RenderscriptFileTypeOverrider : FileTypeOverrider {
  override fun getOverriddenFileType(file: VirtualFile): FileType? =
    if (file.nameSequence.endsWith(".rs", ignoreCase = true) && !file.isDirectory && isInRenderscriptFolder(file)) {
      AndroidRenderscriptFileType.INSTANCE
    }
    else null
}

private fun isInRenderscriptFolder(file: VirtualFile): Boolean {
  val ancestors = generateSequence(file.parent) { it.parent }
  val nearestSrc = ancestors.indexOfFirst { it.nameSequence.contentEquals("src") }
  return nearestSrc >= 2 &&
    ancestors.elementAt(nearestSrc - 2).nameSequence.contentEquals("rs") &&
    ancestors.take(nearestSrc + 2).none { it.findChild("Cargo.toml") != null }
}
