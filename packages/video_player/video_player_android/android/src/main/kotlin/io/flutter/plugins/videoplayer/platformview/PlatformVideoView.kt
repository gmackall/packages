// Copyright 2013 The Flutter Authors
// Use of this source code is governed by a BSD-style license that can be
// found in the LICENSE file.
package io.flutter.plugins.videoplayer.platformview

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import io.flutter.plugin.platform.PlatformView

/**
 * A class used to create a native video view that can be embedded in a Flutter app. It wraps an
 * [ExoPlayer] instance and displays its video content.
 */
internal class PlatformVideoView
@OptIn(UnstableApi::class)
/**
 * Constructs a new PlatformVideoView.
 *
 * @param context The context in which the view is running.
 * @param exoPlayer The ExoPlayer instance used to play the video.
 */
constructor(context: Context, exoPlayer: ExoPlayer) : PlatformView {
  private val surfaceView: VideoSurfaceView = VideoSurfaceView(context, exoPlayer)

  init {
    setupSurfaceWithCallback(exoPlayer)

    if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.N_MR1) {
      // Avoid blank space instead of a video on Android versions below 8 by adjusting video's
      // z-layer within the Android view hierarchy:
      surfaceView.setZOrderMediaOverlay(true)
    }
  }

  private fun setupSurfaceWithCallback(exoPlayer: ExoPlayer) {
    surfaceView.holder.addCallback(
        object : SurfaceHolder.Callback {
          override fun surfaceCreated(holder: SurfaceHolder) {
            surfaceView.onSurfaceCreated()
            if (surfaceView.shouldBindSurface()) {
              surfaceView.pendingAndroid9FirstFrameSeek = false
              bindPlayerToSurface(exoPlayer, holder.surface)
              forceFirstFrameForAndroid9(exoPlayer)
            } else {
              surfaceView.pendingAndroid9FirstFrameSeek =
                  Build.VERSION.SDK_INT == Build.VERSION_CODES.P
            }
          }

          override fun surfaceChanged(
              holder: SurfaceHolder,
              format: Int,
              width: Int,
              height: Int
          ) {}

          override fun surfaceDestroyed(holder: SurfaceHolder) {
            surfaceView.pendingAndroid9FirstFrameSeek = false
            // Use clearVideoSurface to ensure we only unbind if this surface is currently
            // active.
            exoPlayer.clearVideoSurface(holder.surface)
            surfaceView.onSurfaceDestroyed()
          }
        })
  }

  /**
   * A custom SurfaceView that suppresses itself while attached under a hidden ancestor across
   * attach and window visibility transitions (since [SurfaceView] checks only its own visibility
   * when creating its native surface), and re-attaches the player surface when becoming visible
   * again, such as after returning from a full-screen route transition.
   */
  private class VideoSurfaceView(context: Context?, private val exoPlayer: ExoPlayer) :
      SurfaceView(context) {
    var pendingAndroid9FirstFrameSeek: Boolean = false
    private val mainHandler: Handler = Handler(Looper.getMainLooper())
    private var requestedVisibility: Int = VISIBLE
    private var isSuppressed: Boolean = false
    private var isAttached: Boolean = false
    private var isDetaching: Boolean = false
    private var isWindowVisible: Boolean = false
    private var hasDestroyedSurface: Boolean = false
    private var isUpdatingVisibility: Boolean = false
    private var pendingVisibility: Int? = null
    private val suppressAfterSurfaceDestroyed = Runnable {
      if (isAttached &&
          !isDetaching &&
          hasDestroyedSurface &&
          hasHiddenNonWindowAncestor() &&
          !holder.surface.isValid) {
        updateSuppression(suppressed = true)
      }
    }

    fun shouldBindSurface(): Boolean {
      return !isDetaching &&
          (!isAttached || isWindowVisible) &&
          effectiveVisibility() == VISIBLE &&
          !hasHiddenNonWindowAncestor()
    }

    fun onSurfaceCreated() {
      hasDestroyedSurface = false
      cancelPendingSurfaceDestroyedSuppression()
    }

    fun onSurfaceDestroyed() {
      if (!isAttached || isDetaching) {
        return
      }
      hasDestroyedSurface = true
      if (!isSuppressed && hasHiddenNonWindowAncestor()) {
        scheduleSuppressionAfterSurfaceDestroyed()
      }
    }

    private fun scheduleSuppressionAfterSurfaceDestroyed() {
      // On API 26-29, ActivityThread#handleSleeping calls windowStopped(true) (destroying the
      // surface) without marking DecorView INVISIBLE or dispatching onWindowVisibilityChanged.
      // Post at the front of the main queue rather than calling super.setVisibility()
      // synchronously inside SurfaceView's updateSurface() teardown, so the runnable runs before
      // any already-queued wake message while leaving already-mounted foreground surfaces
      // untouched.
      mainHandler.removeCallbacks(suppressAfterSurfaceDestroyed)
      mainHandler.postAtFrontOfQueue(suppressAfterSurfaceDestroyed)
    }

    private fun cancelPendingSurfaceDestroyedSuppression() {
      mainHandler.removeCallbacks(suppressAfterSurfaceDestroyed)
    }

    override fun setVisibility(visibility: Int) {
      requestedVisibility = visibility
      if (isDetaching) {
        if (isUpdatingVisibility) {
          pendingVisibility = effectiveVisibility()
        }
        return
      }
      if (isAttached) {
        val hiddenAncestor = hasHiddenNonWindowAncestor()
        if (isSuppressed && !hiddenAncestor) {
          isSuppressed = false
        } else if (hiddenAncestor &&
            visibility == VISIBLE &&
            (pendingVisibility ?: this.visibility) != VISIBLE) {
          // Keep a non-VISIBLE surface suppressed while an ancestor is still hidden; already-
          // mounted VISIBLE surfaces remain VISIBLE across ordinary foreground hides.
          isSuppressed = true
        }
      }
      applyEffectiveVisibility()
    }

    protected override fun onAttachedToWindow() {
      hasDestroyedSurface = false
      cancelPendingSurfaceDestroyedSuppression()
      isAttached = true
      isWindowVisible = windowVisibility == VISIBLE
      // Suppress before SurfaceView reads getVisibility() and registers with ViewRootImpl.
      updateSuppression(suppressed = hasHiddenNonWindowAncestor())
      super.onAttachedToWindow()
    }

    protected override fun onDetachedFromWindow() {
      isAttached = false
      isWindowVisible = false
      isDetaching = true
      try {
        super.onDetachedFromWindow()
        // Clear suppression and reconcile to requestedVisibility (including any setVisibility()
        // call deferred during super.onDetachedFromWindow()) after SurfaceView tears down and
        // clears mHaveFrame, so visibility is not leaked across detach.
        pendingAndroid9FirstFrameSeek = false
        hasDestroyedSurface = false
        cancelPendingSurfaceDestroyedSuppression()
        isSuppressed = false
        applyEffectiveVisibility()
      } finally {
        isDetaching = false
      }
    }

    protected override fun onWindowVisibilityChanged(visibility: Int) {
      isWindowVisible = visibility == VISIBLE
      if (visibility == VISIBLE) {
        if (isAttached) {
          // Suppress before SurfaceView updates mRequestedVisible / recreates its surface.
          updateSuppression(suppressed = hasHiddenNonWindowAncestor())
        }
        // Skip forwarding if updateSuppression() synchronously detached the view or hid the
        // window, so SurfaceView#mWindowVisibility is not overwritten back to true.
        if (isWindowVisible) {
          super.onWindowVisibilityChanged(visibility)
        }
      } else {
        super.onWindowVisibilityChanged(visibility)
        // Only suppress when the window hides; View#dispatchDetachedFromWindow also delivers
        // onWindowVisibilityChanged(GONE) before onDetachedFromWindow(), which restores
        // visibility during detach.
        if (isAttached && hasHiddenNonWindowAncestor()) {
          updateSuppression(suppressed = true)
        }
      }
    }

    protected override fun onVisibilityChanged(changedView: View, visibility: Int) {
      super.onVisibilityChanged(changedView, visibility)
      val wasSuppressed = isSuppressed
      if (isAttached && !isDetaching) {
        if (!hasHiddenNonWindowAncestor()) {
          updateSuppression(suppressed = false)
        } else if (!isWindowVisible ||
            hasHiddenWindowRoot() ||
            isWindowRoot(changedView) ||
            (hasDestroyedSurface && !holder.surface.isValid)) {
          // Leave already-mounted surfaces VISIBLE across ordinary foreground hides; suppress when
          // the window is hidden, the window root (DecorView) toggles on stop/start (including
          // API 26-29, where windowStopped(false) runs before onWindowVisibilityChanged(VISIBLE)),
          // or the surface was destroyed and released without a subsequent surfaceCreated() (such
          // as API 26-29 ActivityThread#handleSleeping, which leaves DecorView VISIBLE).
          updateSuppression(suppressed = true)
        } else if (hasDestroyedSurface && !isSuppressed) {
          // An ancestor hid after surfaceDestroyed() while updateSurface() has not yet released
          // holder.surface; defer suppression rather than calling super.setVisibility() inside
          // teardown.
          scheduleSuppressionAfterSurfaceDestroyed()
        }
      }
      // When the view becomes visible again, re-attach the current surface. Skip if restoration
      // just cleared suppression, since super.setVisibility already dispatched (or queued)
      // onVisibilityChanged(this, VISIBLE).
      val restoredFromSuppression = wasSuppressed && !isSuppressed
      if (!restoredFromSuppression &&
          visibility == VISIBLE &&
          isShown &&
          shouldBindSurface() &&
          bindPlayerToSurface(exoPlayer, holder.surface) &&
          pendingAndroid9FirstFrameSeek) {
        pendingAndroid9FirstFrameSeek = false
        forceFirstFrameForAndroid9(exoPlayer)
      }
    }

    private fun updateSuppression(suppressed: Boolean) {
      if (suppressed) {
        cancelPendingSurfaceDestroyedSuppression()
      }
      if (isSuppressed == suppressed) {
        return
      }
      isSuppressed = suppressed
      applyEffectiveVisibility()
    }

    private fun effectiveVisibility(): Int {
      return if (isSuppressed && requestedVisibility == VISIBLE) INVISIBLE else requestedVisibility
    }

    private fun applyEffectiveVisibility() {
      val desired = effectiveVisibility()
      if (isUpdatingVisibility) {
        pendingVisibility = desired
        return
      }
      isUpdatingVisibility = true
      try {
        // Serialize super.setVisibility calls because SurfaceView#setVisibility assigns
        // mViewVisibility from its parameter after super.setVisibility dispatches callbacks;
        // nested calls would otherwise leave mViewVisibility out of sync with getVisibility().
        var target = desired
        while (true) {
          pendingVisibility = null
          if (visibility != target) {
            super.setVisibility(target)
          }
          target = pendingVisibility ?: break
        }
      } finally {
        pendingVisibility = null
        isUpdatingVisibility = false
      }
    }

    private fun hasHiddenNonWindowAncestor(): Boolean {
      var current = parent
      while (current is View) {
        // Exclude the window root (DecorView, whose parent is ViewRootImpl) because stopping an
        // Activity marks DecorView INVISIBLE; window visibility handles tearing down the surface.
        if (isWindowRoot(current)) {
          return false
        }
        if (current.visibility != VISIBLE) {
          return true
        }
        current = current.parent
      }
      return false
    }

    private fun hasHiddenWindowRoot(): Boolean {
      var current = parent
      while (current is View) {
        if (isWindowRoot(current)) {
          return current.visibility != VISIBLE
        }
        current = current.parent
      }
      return false
    }

    private fun isWindowRoot(view: View): Boolean {
      val viewParent = view.parent
      return viewParent != null && viewParent !is View
    }
  }

  /**
   * Returns the view associated with this PlatformView.
   *
   * @return The SurfaceView used to display the video.
   */
  override fun getView(): View {
    return surfaceView
  }

  /** Disposes of the resources used by this PlatformView. */
  override fun dispose() {
    surfaceView.holder.surface.release()
  }

  private companion object {
    /** Binds the ExoPlayer to the provided surface, returning whether it was bound. */
    fun bindPlayerToSurface(exoPlayer: ExoPlayer, surface: Surface): Boolean {
      if (!surface.isValid) {
        return false
      }
      exoPlayer.setVideoSurface(surface)
      return true
    }

    /**
     * Workaround for a rendering bug on Android 9 (API 28) where the decoder does not flush its
     * output buffer when a new surface is attached while the player is paused.
     */
    fun forceFirstFrameForAndroid9(exoPlayer: ExoPlayer) {
      if (Build.VERSION.SDK_INT == Build.VERSION_CODES.P && !exoPlayer.playWhenReady) {
        val position = exoPlayer.currentPosition
        exoPlayer.seekTo(if (position == 0L) 1 else position)
      }
    }
  }
}
