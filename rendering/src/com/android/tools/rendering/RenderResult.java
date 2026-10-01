/*
 * Copyright (C) 2013 The Android Open Source Project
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
package com.android.tools.rendering;

import com.android.ide.common.rendering.api.RenderSession;
import com.android.ide.common.rendering.api.ResourceReference;
import com.android.ide.common.rendering.api.ResourceValue;
import com.android.ide.common.rendering.api.Result;
import com.android.ide.common.rendering.api.ViewInfo;
import com.android.tools.rendering.api.EnvironmentContext;
import com.android.tools.rendering.api.IdeaModuleProvider;
import com.android.tools.rendering.api.RenderModelModule;
import com.android.ide.common.rendering.api.RecyclableImage;
import com.android.tools.rendering.imagepool.RecyclableImageDisposer;
import com.google.common.base.MoreObjects;
import com.google.common.collect.ImmutableList;
import com.google.common.collect.ImmutableMap;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiFile;
import java.awt.Dimension;
import java.util.List;
import java.util.Map;
import java.util.concurrent.locks.ReadWriteLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;

public class RenderResult implements Disposable {
  private static Logger LOG = Logger.getInstance(RenderResult.class);

  @NotNull private final Supplier<PsiFile> mySourceFileProvider;
  @NotNull private final RenderLogger myLogger;
  @NotNull private volatile ImmutableList<ViewInfo> myRootViews;
  @NotNull private volatile ImmutableList<ViewInfo> mySystemRootViews;
  @NotNull private final RecyclableImage myImage;
  @NotNull private final Result myRenderResult;
  @NotNull private volatile Map<Object, Map<ResourceReference, ResourceValue>> myDefaultProperties;
  @NotNull private volatile Map<Object, ResourceReference> myDefaultStyles;
  @NotNull private final IdeaModuleProvider myModule;
  @NotNull private final Project myProject;
  private final ReadWriteLock myDisposeLock = new ReentrantReadWriteLock();
  @Nullable private volatile Object myValidatorResult;
  private final boolean myHasRequestedCustomViews;
  @Nullable private final RenderContext myRenderContext;
  private boolean isDisposed;
  private final RenderResultStats myStats;

  /**
   * This is used to cache the dimensions for this result. It is calculated by getting the dimensions
   * of the root ViewInfo.
   * If there are no view infos, this can be used to cache a previous result.
   */
  @NotNull
  private final Dimension myRootViewDimensions;

  public RenderResult(@NotNull Supplier<PsiFile> sourceFileProvider,
                      @NotNull Project project,
                      @NotNull IdeaModuleProvider module,
                      @NotNull RenderLogger logger,
                      @Nullable RenderContext renderContext,
                      boolean hasRequestedCustomViews,
                      @NotNull Result renderResult,
                      @NotNull ImmutableList<ViewInfo> rootViews,
                      @NotNull ImmutableList<ViewInfo> systemRootViews,
                      @NotNull RecyclableImage image,
                      @NotNull Map<Object, Map<ResourceReference, ResourceValue>> defaultProperties,
                      @NotNull Map<Object, ResourceReference> defaultStyles,
                      @Nullable Object validatorResult,
                      @NotNull Dimension rootViewDimensions,
                      @NotNull RenderResultStats stats) {
    myModule = module;
    myProject = project;
    myRenderContext = renderContext;
    mySourceFileProvider = sourceFileProvider;
    myLogger = logger;
    myRenderResult = renderResult;
    myRootViews = rootViews;
    mySystemRootViews = systemRootViews;
    myImage = image;
    myDefaultProperties = defaultProperties;
    myDefaultStyles = defaultStyles;
    myValidatorResult = validatorResult;
    myStats = stats;
    myHasRequestedCustomViews = hasRequestedCustomViews;
    myRootViewDimensions = rootViewDimensions;
  }

  @TestOnly
  protected RenderResult(RenderResult result) {
    this(
      result.mySourceFileProvider,
      result.myProject,
      result.myModule,
      result.myLogger,
      result.myRenderContext,
      result.myHasRequestedCustomViews,
      result.myRenderResult,
      result.myRootViews,
      result.mySystemRootViews,
      result.myImage,
      result.myDefaultProperties,
      result.myDefaultStyles,
      result.myValidatorResult,
      result.myRootViewDimensions,
      result.myStats
    );
  }

  @Override
  public void dispose() {
    myDisposeLock.writeLock().lock();
    try {
      isDisposed = true;
      RecyclableImageDisposer.disposeImage(myImage);
      myRootViews = ImmutableList.of();
      mySystemRootViews = ImmutableList.of();
      myDefaultProperties = ImmutableMap.of();
      myDefaultStyles = ImmutableMap.of();
      myValidatorResult = null;
    } finally {
      myDisposeLock.writeLock().unlock();
    }
  }

  private static Supplier<PsiFile> createSourceFileProvider(
    @NotNull EnvironmentContext environment, @NotNull Supplier<PsiFile> fileProvider
  ) {
    return () -> environment.getOriginalFile(fileProvider.get());
  }

  @NotNull
  private static Dimension getViewDimensions(@Nullable List<ViewInfo> viewInfo) {
    if (viewInfo == null || viewInfo.isEmpty()) return new Dimension(0, 0);
    int minLeft = Integer.MAX_VALUE;
    int minTop = Integer.MAX_VALUE;
    int maxRight = Integer.MIN_VALUE;
    int maxBottom = Integer.MIN_VALUE;
    for (ViewInfo info : viewInfo) {
      minLeft = Math.min(minLeft, info.getLeft());
      minTop = Math.min(minTop, info.getTop());
      maxRight = Math.max(maxRight, info.getRight());
      maxBottom = Math.max(maxBottom, info.getBottom());
    }
    return new Dimension(Math.max(0, maxRight - minLeft), Math.max(0, maxBottom - minTop));
  }

  /**
   * Creates a new {@link RenderResult} from a given RenderTask and RenderSession
   */
  @NotNull
  public static RenderResult create(@NotNull RenderContext renderContext,
                                    @NotNull RenderSession session,
                                    @NotNull Supplier<PsiFile> file,
                                    @NotNull RenderLogger logger,
                                    @NotNull RecyclableImage image,
                                    boolean hasRequestedCustomViews,
                                    boolean showDecorations) {
    List<ViewInfo> rootViews = session.getRootViews();
    List<ViewInfo> systemRootViews = session.getSystemRootViews();
    Map<Object, Map<ResourceReference, ResourceValue>> defaultProperties = null;
    Map<Object, ResourceReference> defaultStyles = null;
    if (session.getResult().isSuccess()) {
      try {
        defaultProperties = session.getDefaultNamespacedProperties();
        defaultStyles = session.getDefaultNamespacedStyles();
      } catch (Throwable t) {
        LOG.warn("Failed to get default properties/styles", t);
      }
    }
    List<ViewInfo> viewsForDimensions = showDecorations ? systemRootViews : (rootViews != null && !rootViews.isEmpty() ? rootViews : systemRootViews);
    RenderResult result = new RenderResult(
      createSourceFileProvider(renderContext.getModule().getEnvironment(), file),
      renderContext.getModule().getProject(),
      renderContext.getModule(),
      logger,
      renderContext,
      hasRequestedCustomViews,
      session.getResult(),
      rootViews != null ? ImmutableList.copyOf(rootViews) : ImmutableList.of(),
      systemRootViews != null ? ImmutableList.copyOf(systemRootViews) : ImmutableList.of(),
      image, // image might be RecyclableImage.NULL if there is no rendered image (as in layout())
      defaultProperties != null ? ImmutableMap.copyOf(defaultProperties) : ImmutableMap.of(),
      defaultStyles != null ? ImmutableMap.copyOf(defaultStyles) : ImmutableMap.of(),
      session.getValidationData(),
      getViewDimensions(viewsForDimensions), RenderResultStats.getEMPTY()
    );

    if (LOG.isDebugEnabled()) {
      LOG.debug(result.toString());
    }

    return result;
  }

  @NotNull
  public static RenderResult create(@NotNull RenderContext renderContext,
                                    @NotNull RenderSession session,
                                    @NotNull Supplier<PsiFile> file,
                                    @NotNull RenderLogger logger,
                                    @NotNull RecyclableImage image,
                                    boolean hasRequestedCustomViews) {
    return create(renderContext, session, file, logger, image, hasRequestedCustomViews, true);
  }

  /**
   * Creates a new {@link RenderResult} from a given RenderTask and RenderSession
   */
  @NotNull
  public RenderResult copyWithNewImageAndRootViewDimensions(
    @NotNull RecyclableImage image,
    @NotNull Dimension rootViewDimensions
  ) {
    return new RenderResult(
      mySourceFileProvider,
      myProject,
      myModule,
      myLogger,
      myRenderContext,
      myHasRequestedCustomViews,
      myRenderResult,
      ImmutableList.of(),
      ImmutableList.of(),
      image,
      myDefaultProperties,
      myDefaultStyles,
      myValidatorResult,
      rootViewDimensions,
      myStats
    );
  }

  /**
   * Creates a new {@link RenderResult} from this with recorded render duration.
   */
  @NotNull
  public RenderResult createWithStats(@NotNull RenderResultStats stats) {
    return new RenderResult(
      mySourceFileProvider,
      myProject,
      myModule,
      myLogger,
      myRenderContext,
      myHasRequestedCustomViews,
      myRenderResult,
      myRootViews,
      mySystemRootViews,
      myImage,
      myDefaultProperties,
      myDefaultStyles,
      myValidatorResult,
      myRootViewDimensions,
      myStats.combine(stats)
    );
  }

  @NotNull
  public static RenderResult createErrorRenderResult(
    @NotNull Result.Status status,
    @NotNull RenderModelModule renderModule,
    @NotNull Supplier<PsiFile> file,
    @Nullable Throwable throwable,
    @NotNull RenderLogger logger) {
    RenderResult result = new RenderResult(
      createSourceFileProvider(renderModule.getEnvironment(), file),
      renderModule.getProject(),
      renderModule,
      logger,
      null,
      false,
      status.createResult("Render error", throwable),
      ImmutableList.of(),
      ImmutableList.of(),
      RecyclableImage.NULL,
      ImmutableMap.of(),
      ImmutableMap.of(),
      null,
      new Dimension(0, 0), RenderResultStats.getEMPTY()
    );

    if (LOG.isDebugEnabled()) {
      LOG.debug(result.toString());
    }

    return result;
  }

  @NotNull
  public static RenderResult createRenderTaskErrorResult(@NotNull RenderModelModule renderModule,
                                                         @NotNull Supplier<PsiFile> file,
                                                         @Nullable Throwable throwable,
                                                         @NotNull RenderLogger logger) {
    return createErrorRenderResult(Result.Status.ERROR_RENDER_TASK, renderModule, file, throwable, logger);
  }

  @NotNull
  public Result getRenderResult() {
    return myRenderResult;
  }

  @NotNull
  public RenderLogger getLogger() {
    return myLogger;
  }

  @NotNull
  public RecyclableImage getRenderedImage() {
    myDisposeLock.readLock().lock();
    try {
      return !isDisposed ? myImage : RecyclableImage.NULL;
    } finally {
      myDisposeLock.readLock().unlock();
    }
  }

  /**
   * Returns the source {@link PsiFile} if available. If you want to access the user source file name, use this method.
   */
  @NotNull
  public PsiFile getSourceFile() {
    return mySourceFileProvider.get();
  }

  @Nullable
  public RenderContext getRenderContext() {
    return myRenderContext;
  }

  @NotNull
  public Project getProject() {
    return myProject;
  }

  /**
   * Reference to the Android module object. Used exclusively by render error contributors.
   * Deprecated. RenderResult should not be the Module holder, obtain the module elsewhere.
   */
  @Deprecated
  @NotNull
  public Module getModule() {
    return myModule.getIdeaModule();
  }

  @NotNull
  public ImmutableList<ViewInfo> getRootViews() {
    return myRootViews;
  }

  @NotNull
  public ImmutableList<ViewInfo> getSystemRootViews() {
    return mySystemRootViews;
  }

  @Nullable
  public Object getValidatorResult() {
    return myValidatorResult;
  }

  /**
   * Returns the default properties map. This map contains a list of the widgets default values for every attribute as returned by layoutlib.
   * The map is index by view cookie.
   */
  @NotNull
  public Map<Object, Map<ResourceReference, ResourceValue>> getDefaultProperties() {
    return myDefaultProperties;
  }

  /**
   * Returns the default style map. This map contains the default style of the widgets as returned by layoutlib.
   * The map is index by view cookie.
   */
  @NotNull
  public Map<Object, ResourceReference> getDefaultStyles() {
    return myDefaultStyles;
  }

  /**
   * Returns whether the render has requested any custom views.
   */
  public boolean hasRequestedCustomViews() {
    return myHasRequestedCustomViews;
  }

  @NotNull
  public Dimension getRootViewDimensions() {
    return myRootViewDimensions;
  }

  @Override
  public String toString() {
    return MoreObjects.toStringHelper(this)
      .add("renderResult", myRenderResult)
      .add("sourceFile", getSourceFile())
      .add("rootViews", myRootViews)
      .add("systemViews", mySystemRootViews)
      .add("stats", myStats)
      .add("rootViewDimensions", myRootViewDimensions)
      .toString();
  }

  @NotNull
  public RenderResultStats getStats() {
    return myStats;
  }
}
