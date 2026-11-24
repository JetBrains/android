/*
 * Copyright (C) 2019 The Android Open Source Project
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
package com.android.tools.idea.deploy;

import com.intellij.openapi.extensions.InternalIgnoreDependencyViolation;
import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.options.ConfigurableProvider;
import org.jetbrains.annotations.Nullable;

// Registered in android-plugin.xml and in the intellij.android.core.plugin.idea module descriptor,
// so it must stay in the plugin descriptor module (Android Studio does not load the module)
@InternalIgnoreDependencyViolation
public class DeploymentConfigurableProvider extends ConfigurableProvider {

  @Nullable
  @Override
  public Configurable createConfigurable() {
    return new DeploymentConfigurable();
  }
}
