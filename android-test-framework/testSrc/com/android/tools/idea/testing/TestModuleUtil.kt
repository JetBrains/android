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
@file:JvmName("TestModuleUtil")

package com.android.tools.idea.testing

import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project

fun Project.findAppModule(): Module = findModule("app")

/**
 * Attempts to find a module which is represented by the given name [name].
 * This method first looks for the qualified name, which is [name] with the project name as a prefix.
 * A Gradle import gives modules such names.
 * Then it looks for an exact match of [name], which a test fixture gives to a module that it creates.
 * Then it looks for any module whose name ends with a dot and [name].
 *
 * Tests that rely on multiple modules of the same name (under different parents) should be very careful when calling this method.
 */
fun Project.findModule(name: String): Module =
  maybeFindModule(name)
    ?: error(
      "Unable to find module with name '$name', existing modules are ${ModuleManager.getInstance(this).modules.joinToString { it.name }}"
    )

/**
 * Attempts to find a module by its full name.
 *
 * This method first tries to find a module using [ModuleManager.findModuleByName]. If that fails, it iterates through all modules and
 * returns the first one whose name exactly matches the given [name].
 *
 * @param name The full name of the module to find.
 * @return The [Module] if found, or `null` otherwise.
 */
fun Project.findModuleByFullName(name: String): Module =
  maybeFindModuleByFullName(name)
    ?: error(
      "Unable to find module with name '$name', existing modules are ${ModuleManager.getInstance(this).modules.joinToString { it.name }}"
    )

private fun Project.maybeFindModuleByFullName(name: String): Module? = runReadAction {
  val moduleManager = ModuleManager.getInstance(this)
  moduleManager.findModuleByName(name) ?: moduleManager.modules.firstOrNull { module -> module.name == name }
}

fun Project.hasModule(name: String): Boolean = maybeFindModule(name) != null

private fun Project.maybeFindModule(name: String): Module? = runReadAction {
  val moduleManager = ModuleManager.getInstance(this)
  moduleManager.findModuleByName("${this.name}.$name")
  ?: moduleManager.findModuleByName(name)
  ?: moduleManager.modules.firstOrNull { module -> module.name.endsWith(".$name") }
}
