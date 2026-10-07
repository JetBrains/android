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
package com.android.tools.profilers.memory

import com.android.tools.profilers.ProfilerContext
import com.android.tools.profilers.StreamingStage
import com.android.tools.profilers.StudioProfilers
import com.android.tools.profilers.memory.adapters.CaptureObject
import com.android.tools.profilers.memory.adapters.MemoryDataProvider
import com.android.tools.profilers.memory.adapters.classifiers.HeapSet
import com.android.tools.profilers.tasks.ProfilerTaskType
import com.android.tools.profilers.tasks.analytics.TaskFinishedState
import com.android.tools.profilers.tasks.analytics.TaskProcessingFailedMetadata
import com.google.common.util.concurrent.MoreExecutors
import com.google.wireless.android.sdk.stats.AndroidProfilerEvent
import com.intellij.openapi.application.ApplicationNamesInfo
import com.intellij.openapi.diagnostic.Logger
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

abstract class BaseMemoryProfilerStage(
  profilers: StudioProfilers,
  val context: ProfilerContext,
  protected val loader: CaptureObjectLoader,
) : StreamingStage(profilers) {

  val captureSelection = MemoryCaptureSelection(context.ideProfilerServices)
  protected var pendingCaptureStartTime = INVALID_START_TIME
  protected var updateCaptureOnSelection = true
  val isPendingCapture
    get() = pendingCaptureStartTime != INVALID_START_TIME

  private var hasExited = false

  companion object {
    const val INVALID_START_TIME = -1L

    private val logger
      get() = Logger.getInstance(BaseMemoryProfilerStage::class.java)
  }

  override fun onExit() {
    captureSelection.selectCaptureEntry(null)
    hasExited = true
  }

  override fun getStageType() = AndroidProfilerEvent.Stage.MEMORY_STAGE

  protected fun doSelectCaptureDuration(durationData: CaptureDurationData<out CaptureObject?>?, joiner: Executor?) {
    pendingCaptureStartTime = INVALID_START_TIME
    if (!captureSelection.selectCaptureEntry(durationData?.captureEntry)) {
      return
    }

    updateCaptureOnSelection = false

    val captureObject = captureSelection.selectedCapture
    val clear = Runnable {
      captureSelection.selectCaptureEntry(null)
      timeline.selectionRange.clear()
      captureSelection.aspect.changed(CaptureSelectionAspect.CURRENT_LOADED_CAPTURE)
    }
    if (captureObject == null) {
      // Loading a capture can fail, in which case we reset everything.
      clear.run()
      return
    }
    captureSelection.classGroupingModel.update()

    // Synchronize selection with the capture object. Do so only if the capture object is not ongoing.
    if (durationData != null && durationData.durationUs != Long.MAX_VALUE) {
      // TODO: (revisit) we have an special case in interacting with RangeSelectionModel
      //  where if the user tries to select a heap dump that is on
      // top of an ongoing live allocation capture (duration == Long.MAX_VALUE),
      // the live capture would take precedence given it always
      // intersects with the previous selection. Here we clear the previous selection first to avoid said interaction.
      timeline.selectionRange.clear()
      val startTimeUs = TimeUnit.NANOSECONDS.toMicros(captureObject.startTimeNs).toDouble()
      val endTimeUs = TimeUnit.NANOSECONDS.toMicros(captureObject.endTimeNs).toDouble()
      timeline.selectionRange.set(startTimeUs, endTimeUs)
    }

    updateCaptureOnSelection = true

    val isTaskBasedUxEnabled = context.ideProfilerServices.featureConfig.isTaskBasedUxEnabled
    val queryRange = timeline.selectionRange
    val load = Runnable {
      // This might be scheduled to run later when this stage has been exited, so need to check
      if (hasExited) return@Runnable

      // TODO: (revisit) - do we want to pass in data range to loadCapture as well?
      val future = loader.loadCapture(captureObject, queryRange, joiner)
      future.addListener(
        Runnable {
          try {
            val loadedCaptureObject = future.get()
            if (captureSelection.finishSelectingCaptureObject(loadedCaptureObject)) {
              captureSelection.selectHeapSet((loadedCaptureObject.heapSets).getDefault())
              // Track that the task has completed by successfully processing and displaying the capture. The non-legacy (O+) Java/Kotlin
              // allocations tracks completion within the AllocationStage class itself instead of here.
              val isJavaKotlinAllocationsTask = studioProfilers.sessionsManager.currentTaskType == ProfilerTaskType.JAVA_KOTLIN_ALLOCATIONS
              val isLegacy = !MemoryDataProvider.getIsLiveAllocationTrackingSupported(studioProfilers)
              if ((!isJavaKotlinAllocationsTask || isLegacy) && isTaskBasedUxEnabled) {
                myTaskTracker.trackTaskFinished(TaskFinishedState.COMPLETED)
              }
            } else {
              // Capture loading failed.
              // TODO: loading has somehow failed - we need to inform users about the error status.
              doSelectCaptureDuration(null, null)
              if (isTaskBasedUxEnabled) {
                myTaskTracker.trackProcessingTaskFailed(TaskProcessingFailedMetadata(cpuCaptureMetadata = null))
              }
            }
            // Triggers the aspect to inform listeners that the heap content/filter has changed.
            captureSelection.refreshSelectedHeap()
          } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            doSelectCaptureDuration(null, null)
            if (isTaskBasedUxEnabled) {
              myTaskTracker.trackProcessingTaskFailed(TaskProcessingFailedMetadata(cpuCaptureMetadata = null))
            }
          } catch (exception: ExecutionException) {
            doSelectCaptureDuration(null, null)
            logger.error(exception)
            if (isTaskBasedUxEnabled) {
              myTaskTracker.trackProcessingTaskFailed(TaskProcessingFailedMetadata(cpuCaptureMetadata = null))
            }
          } catch (_: CancellationException) {
            // No-op: a previous load-capture task is canceled due to another capture being selected and loaded.
          }
        },
        joiner ?: MoreExecutors.directExecutor(),
      )
    }

    context.ideProfilerServices.runAsync(captureObject::canSafelyLoad) { canLoad ->
      when {
        canLoad -> load.run()
        else ->
          context.ideProfilerServices.openYesNoDialog(
            "The hprof file is large, and " +
              ApplicationNamesInfo.getInstance().getFullProductName() +
              " may become unresponsive while " +
              "it parses the data and afterwards. Do you want to continue?",
            "Heap Dump File Too Large",
            load,
            clear,
          )
      }
    }
  }
}

/**
 * Returns the heap to select once a capture loads: the app heap, unless it has no objects and the default heap does. Perfetto heap dumps
 * from older ART versions (e.g. Android 11 and 12) have no heap types, so all their objects are in the default heap.
 */
private fun Collection<HeapSet>.getDefault(): HeapSet? {
  val appHeap = find { it.name == CaptureObject.APP_HEAP_NAME }
  val defaultHeap = find { it.name == CaptureObject.DEFAULT_HEAP_NAME }
  if (appHeap != null && appHeap.isEmpty && defaultHeap != null && !defaultHeap.isEmpty) return defaultHeap
  return appHeap ?: defaultHeap ?: firstOrNull()
}
