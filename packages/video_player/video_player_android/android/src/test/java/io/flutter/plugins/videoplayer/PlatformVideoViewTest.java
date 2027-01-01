// Copyright 2013 The Flutter Authors
// Use of this source code is governed by a BSD-style license that can be
// found in the LICENSE file.

package io.flutter.plugins.videoplayer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.*;
import static org.robolectric.util.reflector.Reflector.reflector;

import android.app.Activity;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.FrameLayout;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.test.core.app.ApplicationProvider;
import io.flutter.plugins.videoplayer.platformview.PlatformVideoView;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.stubbing.Answer;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.RealObject;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowSurfaceView;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.util.ReflectionHelpers.ClassParameter;
import org.robolectric.util.reflector.Direct;
import org.robolectric.util.reflector.ForType;

/** Unit tests for {@link PlatformVideoView}. */
@RunWith(RobolectricTestRunner.class)
public class PlatformVideoViewTest {
  private final List<TestHost> hosts = new ArrayList<>();

  @After
  public void tearDown() {
    for (TestHost host : hosts) {
      host.close();
    }
    hosts.clear();
  }

  private TestHost createHost() {
    final TestHost host = new TestHost();
    hosts.add(host);
    return host;
  }

  @Test
  @Config(sdk = 34)
  public void surfaceCreatedBindsSurfaceWithoutSeekOutsideAndroid9() throws Exception {
    final Context context = ApplicationProvider.getApplicationContext();
    final ExoPlayer exoPlayer = mock(ExoPlayer.class);

    final PlatformVideoView view = new PlatformVideoView(context, exoPlayer);

    // Get the internal SurfaceView via reflection for testing.
    final Field field = PlatformVideoView.class.getDeclaredField("surfaceView");
    field.setAccessible(true);
    final SurfaceView surfaceView = (SurfaceView) field.get(view);

    // Bypass FakeSurfaceHolder to get the callback registered by PlatformVideoView
    ShadowSurfaceView shadowView = Shadows.shadowOf(surfaceView);
    Iterable<SurfaceHolder.Callback> callbacks = shadowView.getFakeSurfaceHolder().getCallbacks();
    assertNotNull("SurfaceCallbacks should not be null", callbacks);

    SurfaceHolder.Callback callback = callbacks.iterator().next();
    assertNotNull("Callback must exist", callback);

    Surface mockSurface = mock(Surface.class);
    when(mockSurface.isValid()).thenReturn(true);
    SurfaceHolder mockHolder = mock(SurfaceHolder.class);
    when(mockHolder.getSurface()).thenReturn(mockSurface);

    // Trigger manually
    callback.surfaceCreated(mockHolder);

    // Verify it used the manual surface mechanism instead of setVideoSurfaceView()
    verify(exoPlayer).setVideoSurface(mockSurface);
    verify(exoPlayer, never()).seekTo(anyLong());
  }

  @Test
  @Config(sdk = Build.VERSION_CODES.P)
  public void surfaceCreatedSeeksOnAndroid9() throws Exception {
    final Context context = ApplicationProvider.getApplicationContext();
    final ExoPlayer exoPlayer = mock(ExoPlayer.class);
    final PlatformVideoView view = new PlatformVideoView(context, exoPlayer);

    final Field field = PlatformVideoView.class.getDeclaredField("surfaceView");
    field.setAccessible(true);
    final SurfaceView surfaceView = (SurfaceView) field.get(view);

    ShadowSurfaceView shadowView = Shadows.shadowOf(surfaceView);
    Iterable<SurfaceHolder.Callback> callbacks = shadowView.getFakeSurfaceHolder().getCallbacks();
    assertNotNull("SurfaceCallbacks should not be null", callbacks);

    SurfaceHolder.Callback callback = callbacks.iterator().next();
    assertNotNull("Callback must exist", callback);

    Surface mockSurface = mock(Surface.class);
    when(mockSurface.isValid()).thenReturn(true);
    SurfaceHolder mockHolder = mock(SurfaceHolder.class);
    when(mockHolder.getSurface()).thenReturn(mockSurface);
    when(exoPlayer.getPlayWhenReady()).thenReturn(false);
    when(exoPlayer.getCurrentPosition()).thenReturn(0L);

    callback.surfaceCreated(mockHolder);

    verify(exoPlayer).setVideoSurface(mockSurface);
    verify(exoPlayer).seekTo(1);
  }

  @Test
  @Config(sdk = 34)
  public void rebindsSurfaceWhenVisibilityChangesToVisible() throws Exception {
    final Context context = ApplicationProvider.getApplicationContext();
    final ExoPlayer exoPlayer = mock(ExoPlayer.class);
    final PlatformVideoView view = new PlatformVideoView(context, exoPlayer);

    final Field field = PlatformVideoView.class.getDeclaredField("surfaceView");
    field.setAccessible(true);
    final SurfaceView surfaceView = spy((SurfaceView) Objects.requireNonNull(field.get(view)));
    when(surfaceView.isShown()).thenReturn(true);
    field.set(view, surfaceView); // Inject the spy back

    Surface mockSurface = mock(Surface.class);
    when(mockSurface.isValid()).thenReturn(true);
    SurfaceHolder mockHolder = mock(SurfaceHolder.class);
    when(mockHolder.getSurface()).thenReturn(mockSurface);
    when(surfaceView.getHolder()).thenReturn(mockHolder);

    // Trigger visibility changed
    Method method = View.class.getDeclaredMethod("onVisibilityChanged", View.class, int.class);
    method.setAccessible(true);
    method.invoke(surfaceView, surfaceView, View.VISIBLE);

    verify(exoPlayer).setVideoSurface(mockSurface);
    verify(exoPlayer, never()).seekTo(anyLong());
  }

  @Test
  @Config(sdk = 34, shadows = RecordingShadowSurfaceView.class)
  public void hiddenAncestorBackgroundAndResumeSuppressesBeforeSuperAndSkipsBind() {
    final ExoPlayer exoPlayer = mock(ExoPlayer.class);
    final TestHost host = createHost();
    final PlatformVideoView platformView = new PlatformVideoView(host.activity, exoPlayer);
    final SurfaceView surfaceView = (SurfaceView) platformView.getView();
    final RecordingShadowSurfaceView shadow = Shadow.extract(surfaceView);
    // Attach with an initially invalid surface (matching real Android before surfaceCreated), then
    // verify an ordinary foreground hide preserves visibility so the mounted surface is kept.
    shadow.setSurface(createMockSurface(false));
    host.mutatorView.addView(surfaceView);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());
    assertEquals(Integer.valueOf(View.VISIBLE), shadow.visibilityAtAttach);
    assertTrue(getSurfaceViewBooleanField(surfaceView, "mViewVisibility"));
    shadow.setSurface(createMockSurface(true));

    host.mutatorView.setVisibility(View.GONE);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());
    assertTrue(getSurfaceViewBooleanField(surfaceView, "mViewVisibility"));

    // Backgrounding hides DecorView and marks the window GONE.
    host.decorView.setVisibility(View.INVISIBLE);
    assertEquals(View.INVISIBLE, surfaceView.getVisibility());
    assertFalse(getSurfaceViewBooleanField(surfaceView, "mViewVisibility"));

    host.dispatchWindowVisibility(View.GONE);
    assertEquals(View.INVISIBLE, surfaceView.getVisibility());
    assertFalse(getSurfaceViewBooleanField(surfaceView, "mRequestedVisible"));

    // Resuming must keep the SurfaceView suppressed before SurfaceView#onWindowVisibilityChanged
    // runs so it cannot recreate its native Surface.
    shadow.windowVisibilitySnapshots.clear();
    host.decorView.setVisibility(View.VISIBLE);
    host.dispatchWindowVisibility(View.VISIBLE);

    assertEquals(1, shadow.windowVisibilitySnapshots.size());
    final WindowVisibilitySnapshot resumeSnapshot = shadow.windowVisibilitySnapshots.get(0);
    assertEquals(View.VISIBLE, resumeSnapshot.windowVisibility);
    assertEquals(View.INVISIBLE, resumeSnapshot.viewVisibilityBeforeSuper);
    assertFalse(resumeSnapshot.mViewVisibilityBeforeSuper);
    assertEquals(View.INVISIBLE, surfaceView.getVisibility());
    assertFalse(getSurfaceViewBooleanField(surfaceView, "mRequestedVisible"));

    // Even if surfaceCreated fires while still hidden, ExoPlayer must not bind or seek.
    getSurfaceCallback(shadow).surfaceCreated(createMockHolder(createMockSurface(true)));
    verify(exoPlayer, never()).setVideoSurface(any());
    verify(exoPlayer, never()).seekTo(anyLong());
  }

  @Test
  @Config(sdk = 34, shadows = RecordingShadowSurfaceView.class)
  public void hiddenAncestorResumeWithoutPriorWindowGoneSuppressesBeforeSuper() {
    final ExoPlayer exoPlayer = mock(ExoPlayer.class);
    final TestHost host = createHost();
    final PlatformVideoView platformView = new PlatformVideoView(host.activity, exoPlayer);
    final SurfaceView surfaceView = (SurfaceView) platformView.getView();
    final RecordingShadowSurfaceView shadow = Shadow.extract(surfaceView);
    shadow.setSurface(createMockSurface(false));

    host.mutatorView.addView(surfaceView);
    shadow.setSurface(createMockSurface(true));
    host.mutatorView.setVisibility(View.GONE);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());
    shadow.windowVisibilitySnapshots.clear();

    host.dispatchWindowVisibility(View.VISIBLE);

    assertEquals(1, shadow.windowVisibilitySnapshots.size());
    final WindowVisibilitySnapshot snapshot = shadow.windowVisibilitySnapshots.get(0);
    assertEquals(View.INVISIBLE, snapshot.viewVisibilityBeforeSuper);
    assertFalse(snapshot.mViewVisibilityBeforeSuper);
    assertFalse(getSurfaceViewBooleanField(surfaceView, "mRequestedVisible"));
    assertEquals(View.INVISIBLE, surfaceView.getVisibility());
    verify(exoPlayer, never()).setVideoSurface(any());
  }

  @Test
  @Config(sdk = Build.VERSION_CODES.P, shadows = RecordingShadowSurfaceView.class)
  public void hiddenAncestorDecorViewInvisibleSuppressesBeforeWindowGoneAndSkipsAndroid9Seek() {
    final ExoPlayer exoPlayer = mock(ExoPlayer.class);
    when(exoPlayer.getPlayWhenReady()).thenReturn(false);
    when(exoPlayer.getCurrentPosition()).thenReturn(0L);
    final TestHost host = createHost();
    final PlatformVideoView platformView = new PlatformVideoView(host.activity, exoPlayer);
    final SurfaceView surfaceView = (SurfaceView) platformView.getView();
    final RecordingShadowSurfaceView shadow = Shadow.extract(surfaceView);
    shadow.setSurface(createMockSurface(false));

    host.mutatorView.addView(surfaceView);
    host.mutatorView.setVisibility(View.GONE);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());

    // On API 26-29, ActivityThread sets DecorView INVISIBLE on stop; suppressing immediately
    // prevents Activity#performRestart() -> windowStopped(false) from recreating the surface
    // before onWindowVisibilityChanged(VISIBLE).
    host.decorView.setVisibility(View.INVISIBLE);
    assertEquals(View.INVISIBLE, surfaceView.getVisibility());
    assertFalse(getSurfaceViewBooleanField(surfaceView, "mViewVisibility"));

    host.decorView.setVisibility(View.VISIBLE);
    assertEquals(View.INVISIBLE, surfaceView.getVisibility());

    getSurfaceCallback(shadow).surfaceCreated(createMockHolder(createMockSurface(true)));
    verify(exoPlayer, never()).setVideoSurface(any());
    verify(exoPlayer, never()).seekTo(anyLong());
  }

  @Test
  @Config(sdk = 34, shadows = RecordingShadowSurfaceView.class)
  public void restoringHiddenAncestorAfterResumeRestoresVisibilityAndRebindsOnce() {
    final ExoPlayer exoPlayer = mock(ExoPlayer.class);
    final TestHost host = createHost();
    final PlatformVideoView platformView = new PlatformVideoView(host.activity, exoPlayer);
    final SurfaceView surfaceView = (SurfaceView) platformView.getView();
    final RecordingShadowSurfaceView shadow = Shadow.extract(surfaceView);
    final Surface validSurface = createMockSurface(true);
    shadow.setSurface(createMockSurface(false));

    host.mutatorView.addView(surfaceView);
    shadow.setSurface(validSurface);
    host.mutatorView.setVisibility(View.GONE);
    host.decorView.setVisibility(View.INVISIBLE);
    host.dispatchWindowVisibility(View.GONE);
    host.decorView.setVisibility(View.VISIBLE);
    host.dispatchWindowVisibility(View.VISIBLE);
    assertEquals(View.INVISIBLE, surfaceView.getVisibility());
    verify(exoPlayer, never()).setVideoSurface(any());

    host.mutatorView.setVisibility(View.VISIBLE);

    assertEquals(View.VISIBLE, surfaceView.getVisibility());
    assertTrue(getSurfaceViewBooleanField(surfaceView, "mViewVisibility"));
    verify(exoPlayer, times(1)).setVideoSurface(validSurface);
  }

  @Test
  @Config(sdk = 34, shadows = RecordingShadowSurfaceView.class)
  public void restoringHiddenAncestorWithInvalidSurfaceBindsOnSurfaceCreated() {
    final ExoPlayer exoPlayer = mock(ExoPlayer.class);
    final TestHost host = createHost();
    final PlatformVideoView platformView = new PlatformVideoView(host.activity, exoPlayer);
    final SurfaceView surfaceView = (SurfaceView) platformView.getView();
    final RecordingShadowSurfaceView shadow = Shadow.extract(surfaceView);
    shadow.setSurface(createMockSurface(false));

    host.mutatorView.addView(surfaceView);
    host.mutatorView.setVisibility(View.GONE);
    host.dispatchWindowVisibility(View.GONE);
    host.dispatchWindowVisibility(View.VISIBLE);
    assertEquals(View.INVISIBLE, surfaceView.getVisibility());

    host.mutatorView.setVisibility(View.VISIBLE);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());
    assertTrue(getSurfaceViewBooleanField(surfaceView, "mViewVisibility"));
    verify(exoPlayer, never()).setVideoSurface(any());

    final Surface recreatedSurface = createMockSurface(true);
    shadow.setSurface(recreatedSurface);
    getSurfaceCallback(shadow).surfaceCreated(createMockHolder(recreatedSurface));
    verify(exoPlayer, times(1)).setVideoSurface(recreatedSurface);
  }

  @Test
  @Config(sdk = 34, shadows = RecordingShadowSurfaceView.class)
  public void initialAttachUnderHiddenAncestorSuppressesBeforeSuperAndRestoresWhenShown() {
    final TestHost host = createHost();

    // Case 1: added while detached under a GONE ancestor, then subtree attaches.
    final ExoPlayer gonePlayer = mock(ExoPlayer.class);
    final Surface goneSurface = createMockSurface(true);
    final FrameLayout detachedGoneMutator = new FrameLayout(host.activity);
    detachedGoneMutator.setVisibility(View.GONE);
    final SurfaceView goneSurfaceView =
        (SurfaceView) new PlatformVideoView(host.activity, gonePlayer).getView();
    final RecordingShadowSurfaceView goneShadow = Shadow.extract(goneSurfaceView);
    goneShadow.setSurface(goneSurface);

    detachedGoneMutator.addView(goneSurfaceView);
    assertEquals(View.VISIBLE, goneSurfaceView.getVisibility());

    host.flutterView.addView(detachedGoneMutator);
    assertEquals(Integer.valueOf(View.INVISIBLE), goneShadow.visibilityAtAttach);
    assertEquals(View.INVISIBLE, goneSurfaceView.getVisibility());
    assertFalse(getSurfaceViewBooleanField(goneSurfaceView, "mViewVisibility"));
    assertFalse(getSurfaceViewBooleanField(goneSurfaceView, "mRequestedVisible"));

    detachedGoneMutator.setVisibility(View.VISIBLE);
    assertEquals(View.VISIBLE, goneSurfaceView.getVisibility());
    assertTrue(getSurfaceViewBooleanField(goneSurfaceView, "mViewVisibility"));
    verify(gonePlayer, times(1)).setVideoSurface(goneSurface);

    // Case 2: added directly into an already-attached INVISIBLE ancestor.
    final ExoPlayer invisiblePlayer = mock(ExoPlayer.class);
    final Surface invisibleSurface = createMockSurface(true);
    host.mutatorView.setVisibility(View.INVISIBLE);
    final SurfaceView invisibleSurfaceView =
        (SurfaceView) new PlatformVideoView(host.activity, invisiblePlayer).getView();
    final RecordingShadowSurfaceView invisibleShadow = Shadow.extract(invisibleSurfaceView);
    invisibleShadow.setSurface(invisibleSurface);

    host.mutatorView.addView(invisibleSurfaceView);
    assertEquals(Integer.valueOf(View.INVISIBLE), invisibleShadow.visibilityAtAttach);
    assertEquals(View.INVISIBLE, invisibleSurfaceView.getVisibility());
    assertFalse(getSurfaceViewBooleanField(invisibleSurfaceView, "mViewVisibility"));

    host.mutatorView.setVisibility(View.VISIBLE);
    assertEquals(View.VISIBLE, invisibleSurfaceView.getVisibility());
    assertTrue(getSurfaceViewBooleanField(invisibleSurfaceView, "mViewVisibility"));
    verify(invisiblePlayer, times(1)).setVideoSurface(invisibleSurface);
  }

  @Test
  @Config(sdk = 34, shadows = RecordingShadowSurfaceView.class)
  public void normalVisibleAncestorBackgroundAndResumeDoesNotSuppressAndBinds() {
    final ExoPlayer exoPlayer = mock(ExoPlayer.class);
    final TestHost host = createHost();
    final SurfaceView surfaceView =
        (SurfaceView) new PlatformVideoView(host.activity, exoPlayer).getView();
    final RecordingShadowSurfaceView shadow = Shadow.extract(surfaceView);
    shadow.setSurface(createMockSurface(false));

    host.mutatorView.addView(surfaceView);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());

    host.decorView.setVisibility(View.INVISIBLE);
    host.dispatchWindowVisibility(View.GONE);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());
    assertFalse(getSurfaceViewBooleanField(surfaceView, "mWindowVisibility"));
    assertFalse(getSurfaceViewBooleanField(surfaceView, "mRequestedVisible"));

    shadow.windowVisibilitySnapshots.clear();
    host.decorView.setVisibility(View.VISIBLE);
    host.dispatchWindowVisibility(View.VISIBLE);
    assertEquals(1, shadow.windowVisibilitySnapshots.size());
    assertEquals(View.VISIBLE, shadow.windowVisibilitySnapshots.get(0).viewVisibilityBeforeSuper);
    assertTrue(shadow.windowVisibilitySnapshots.get(0).mViewVisibilityBeforeSuper);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());

    final Surface newSurface = createMockSurface(true);
    shadow.setSurface(newSurface);
    getSurfaceCallback(shadow).surfaceCreated(createMockHolder(newSurface));
    verify(exoPlayer, times(1)).setVideoSurface(newSurface);
  }

  @Test
  @Config(sdk = 34, shadows = RecordingShadowSurfaceView.class)
  public void decorViewInvisibleDoesNotCountAsHiddenAncestor() {
    final ExoPlayer exoPlayer = mock(ExoPlayer.class);
    final TestHost host = createHost();
    final SurfaceView surfaceView =
        (SurfaceView) new PlatformVideoView(host.activity, exoPlayer).getView();
    final RecordingShadowSurfaceView shadow = Shadow.extract(surfaceView);
    shadow.setSurface(createMockSurface(false));

    host.mutatorView.addView(surfaceView);
    host.decorView.setVisibility(View.INVISIBLE);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());

    host.dispatchWindowVisibility(View.GONE);
    host.dispatchWindowVisibility(View.VISIBLE);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());

    final Surface surface = createMockSurface(true);
    getSurfaceCallback(shadow).surfaceCreated(createMockHolder(surface));
    verify(exoPlayer, times(1)).setVideoSurface(surface);

    // A new view attached while DecorView is INVISIBLE is also not treated as hidden.
    final SurfaceView attachedWhileDecorHidden =
        (SurfaceView) new PlatformVideoView(host.activity, mock(ExoPlayer.class)).getView();
    final RecordingShadowSurfaceView attachedShadow = Shadow.extract(attachedWhileDecorHidden);
    attachedShadow.setSurface(createMockSurface(false));
    host.mutatorView.addView(attachedWhileDecorHidden);
    assertEquals(Integer.valueOf(View.VISIBLE), attachedShadow.visibilityAtAttach);
    assertEquals(View.VISIBLE, attachedWhileDecorHidden.getVisibility());

    host.decorView.setVisibility(View.VISIBLE);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());
    assertEquals(View.VISIBLE, attachedWhileDecorHidden.getVisibility());
  }

  @Test
  @Config(sdk = 34, shadows = RecordingShadowSurfaceView.class)
  public void hidingAndRestoringAncestorWhileBackgroundedTracksSuppressionCleanly() {
    final ExoPlayer exoPlayer = mock(ExoPlayer.class);
    final TestHost host = createHost();
    final SurfaceView surfaceView =
        (SurfaceView) new PlatformVideoView(host.activity, exoPlayer).getView();
    final RecordingShadowSurfaceView shadow = Shadow.extract(surfaceView);
    shadow.setSurface(createMockSurface(false));

    host.mutatorView.addView(surfaceView);
    shadow.setSurface(createMockSurface(true));
    host.decorView.setVisibility(View.INVISIBLE);
    host.dispatchWindowVisibility(View.GONE);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());
    assertFalse(getSurfaceViewBooleanField(surfaceView, "mWindowVisibility"));
    assertFalse(getSurfaceViewBooleanField(surfaceView, "mRequestedVisible"));

    // Hiding while already backgrounded suppresses immediately.
    host.mutatorView.setVisibility(View.GONE);
    assertEquals(View.INVISIBLE, surfaceView.getVisibility());
    assertFalse(getSurfaceViewBooleanField(surfaceView, "mViewVisibility"));

    // Restoring while still backgrounded clears suppression without binding while DecorView is
    // still INVISIBLE.
    host.mutatorView.setVisibility(View.VISIBLE);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());
    verify(exoPlayer, never()).setVideoSurface(any());

    // Hiding again before resuming suppresses again so resume does not request a surface.
    host.mutatorView.setVisibility(View.GONE);
    assertEquals(View.INVISIBLE, surfaceView.getVisibility());

    host.decorView.setVisibility(View.VISIBLE);
    host.dispatchWindowVisibility(View.VISIBLE);
    assertEquals(View.INVISIBLE, surfaceView.getVisibility());
    assertFalse(getSurfaceViewBooleanField(surfaceView, "mRequestedVisible"));
    verify(exoPlayer, never()).setVideoSurface(any());
  }

  @Test
  @Config(sdk = 34, shadows = RecordingShadowSurfaceView.class)
  public void nestedHiddenAncestorsStaySuppressedUntilAllAreVisible() {
    final ExoPlayer exoPlayer = mock(ExoPlayer.class);
    final TestHost host = createHost();
    final FrameLayout grandparent = new FrameLayout(host.activity);
    final FrameLayout parent = new FrameLayout(host.activity);
    grandparent.setVisibility(View.GONE);
    parent.setVisibility(View.GONE);
    grandparent.addView(parent);

    final SurfaceView surfaceView =
        (SurfaceView) new PlatformVideoView(host.activity, exoPlayer).getView();
    final RecordingShadowSurfaceView shadow = Shadow.extract(surfaceView);
    final Surface validSurface = createMockSurface(true);
    shadow.setSurface(validSurface);
    parent.addView(surfaceView);

    host.flutterView.addView(grandparent);
    assertEquals(View.INVISIBLE, surfaceView.getVisibility());

    parent.setVisibility(View.VISIBLE);
    assertEquals(View.INVISIBLE, surfaceView.getVisibility());
    verify(exoPlayer, never()).setVideoSurface(any());

    grandparent.setVisibility(View.VISIBLE);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());
    verify(exoPlayer, times(1)).setVideoSurface(validSurface);
  }

  @Test
  @Config(sdk = 34, shadows = RecordingShadowSurfaceView.class)
  public void detachWhileSuppressedRestoresVisibilityWithoutBinding() {
    final ExoPlayer exoPlayer = mock(ExoPlayer.class);
    final TestHost host = createHost();
    final AtomicBoolean removeOnShow = new AtomicBoolean(false);
    final FrameLayout removingMutator =
        new FrameLayout(host.activity) {
          @Override
          protected void onVisibilityChanged(View changedView, int visibility) {
            super.onVisibilityChanged(changedView, visibility);
            if (removeOnShow.getAndSet(false) && visibility == View.VISIBLE) {
              removeAllViews();
            }
          }
        };
    removingMutator.setVisibility(View.GONE);
    host.flutterView.addView(removingMutator);

    final SurfaceView directRemoveView =
        (SurfaceView) new PlatformVideoView(host.activity, exoPlayer).getView();
    final RecordingShadowSurfaceView directShadow = Shadow.extract(directRemoveView);
    directShadow.setSurface(createMockSurface(true));
    removingMutator.addView(directRemoveView);
    assertEquals(View.INVISIBLE, directRemoveView.getVisibility());

    removingMutator.removeView(directRemoveView);
    assertEquals(View.VISIBLE, directRemoveView.getVisibility());
    verify(exoPlayer, never()).setVideoSurface(any());

    // Removing the view during the parent's own onVisibilityChanged(VISIBLE) runs
    // onDetachedFromWindow while the parent is already VISIBLE; isDetaching prevents binding.
    final ExoPlayer removeOnShowPlayer = mock(ExoPlayer.class);
    final SurfaceView removeOnShowView =
        (SurfaceView) new PlatformVideoView(host.activity, removeOnShowPlayer).getView();
    final RecordingShadowSurfaceView removeOnShowShadow = Shadow.extract(removeOnShowView);
    removeOnShowShadow.setSurface(createMockSurface(true));
    removingMutator.addView(removeOnShowView);
    assertEquals(View.INVISIBLE, removeOnShowView.getVisibility());

    removeOnShow.set(true);
    removingMutator.setVisibility(View.VISIBLE);
    assertEquals(View.VISIBLE, removeOnShowView.getVisibility());
    verify(removeOnShowPlayer, never()).setVideoSurface(any());
  }

  @Test
  @Config(sdk = 34, shadows = RecordingShadowSurfaceView.class)
  public void externalVisibilityPreservedAndParentRestoreInteroperates() {
    final ExoPlayer exoPlayer = mock(ExoPlayer.class);
    final TestHost host = createHost();
    final SurfaceView surfaceView =
        (SurfaceView) new PlatformVideoView(host.activity, exoPlayer).getView();
    final RecordingShadowSurfaceView shadow = Shadow.extract(surfaceView);
    shadow.setSurface(createMockSurface(false));

    host.mutatorView.setVisibility(View.GONE);
    host.mutatorView.addView(surfaceView);
    assertEquals(View.INVISIBLE, surfaceView.getVisibility());

    // Caller requesting VISIBLE while suppressed stays INVISIBLE until the ancestor is shown.
    surfaceView.setVisibility(View.VISIBLE);
    assertEquals(View.INVISIBLE, surfaceView.getVisibility());
    host.mutatorView.setVisibility(View.VISIBLE);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());

    // Caller requesting GONE while suppressed is preserved when the ancestor is shown.
    host.mutatorView.setVisibility(View.GONE);
    host.dispatchWindowVisibility(View.GONE);
    assertEquals(View.INVISIBLE, surfaceView.getVisibility());
    surfaceView.setVisibility(View.GONE);
    assertEquals(View.GONE, surfaceView.getVisibility());
    host.dispatchWindowVisibility(View.VISIBLE);
    host.mutatorView.setVisibility(View.VISIBLE);
    assertEquals(View.GONE, surfaceView.getVisibility());

    // Caller requesting INVISIBLE while suppressed is preserved when the ancestor is shown.
    surfaceView.setVisibility(View.VISIBLE);
    host.mutatorView.setVisibility(View.GONE);
    host.dispatchWindowVisibility(View.GONE);
    assertEquals(View.INVISIBLE, surfaceView.getVisibility());
    surfaceView.setVisibility(View.INVISIBLE);
    host.dispatchWindowVisibility(View.VISIBLE);
    host.mutatorView.setVisibility(View.VISIBLE);
    assertEquals(View.INVISIBLE, surfaceView.getVisibility());

    // Interop with an ancestor (such as an engine-side FlutterMutatorView fix) that restores the
    // child to VISIBLE during its own onVisibilityChanged(VISIBLE) before child dispatch.
    final AtomicInteger observedVisibilityAfterParentRestore = new AtomicInteger(-1);
    final FrameLayout restoringParent =
        new FrameLayout(host.activity) {
          @Override
          protected void onVisibilityChanged(View changedView, int visibility) {
            super.onVisibilityChanged(changedView, visibility);
            if (changedView == this && visibility == View.VISIBLE && getChildCount() > 0) {
              final View child = getChildAt(0);
              child.setVisibility(View.VISIBLE);
              observedVisibilityAfterParentRestore.set(child.getVisibility());
            }
          }
        };
    restoringParent.setVisibility(View.GONE);
    host.flutterView.addView(restoringParent);

    final SurfaceView interopView =
        (SurfaceView) new PlatformVideoView(host.activity, mock(ExoPlayer.class)).getView();
    final RecordingShadowSurfaceView interopShadow = Shadow.extract(interopView);
    interopShadow.setSurface(createMockSurface(false));
    restoringParent.addView(interopView);
    assertEquals(View.INVISIBLE, interopView.getVisibility());

    restoringParent.setVisibility(View.VISIBLE);
    assertEquals(View.VISIBLE, observedVisibilityAfterParentRestore.get());
    assertEquals(View.VISIBLE, interopView.getVisibility());
  }

  @Test
  @Config(sdk = 34, shadows = RecordingShadowSurfaceView.class)
  public void reentrantVisibilityChangeKeepsSurfaceViewMViewVisibilityInSync() throws Exception {
    final ExoPlayer exoPlayer = mock(ExoPlayer.class);
    final TestHost host = createHost();
    final SurfaceView surfaceView =
        (SurfaceView) new PlatformVideoView(host.activity, exoPlayer).getView();
    final RecordingShadowSurfaceView shadow = Shadow.extract(surfaceView);
    shadow.setSurface(createMockSurface(true));

    host.mutatorView.setVisibility(View.GONE);
    host.mutatorView.addView(surfaceView);
    assertEquals(View.INVISIBLE, surfaceView.getVisibility());
    assertFalse(getSurfaceViewBooleanField(surfaceView, "mViewVisibility"));

    // Simulate a re-entrant setVisibility(GONE) firing synchronously inside
    // SurfaceView#setVisibility(VISIBLE)'s super.setVisibility() dispatch.
    final Answer<Object> hideOnBind =
        invocation -> {
          surfaceView.setVisibility(View.GONE);
          return null;
        };
    doAnswer(hideOnBind).when(exoPlayer).setVideoSurface(any());

    host.mutatorView.setVisibility(View.VISIBLE);

    assertEquals(View.GONE, surfaceView.getVisibility());
    assertFalse(getSurfaceViewBooleanField(surfaceView, "mViewVisibility"));

    // Reverse re-entrancy: suppressing to INVISIBLE re-entrantly triggers showing the ancestor
    // inside SurfaceView#setVisibility(INVISIBLE)'s onVisibilityChanged(this, INVISIBLE) dispatch
    // before SurfaceView#setVisibility updates mViewVisibility = false.
    final ExoPlayer reversePlayer = mock(ExoPlayer.class);
    final FrameLayout reverseMutator = new FrameLayout(host.activity);
    host.flutterView.addView(reverseMutator);
    final PlatformVideoView reversePlatformView =
        new PlatformVideoView(host.activity, reversePlayer);
    final SurfaceView reverseView = spySurfaceView(reversePlatformView);
    final RecordingShadowSurfaceView reverseShadow = Shadow.extract(reverseView);
    reverseShadow.setSurface(createMockSurface(false));
    reverseMutator.addView(reverseView);
    reverseMutator.setVisibility(View.GONE);

    final AtomicBoolean triggered = new AtomicBoolean(false);
    final Answer<Object> showOnSuppress =
        invocation -> {
          final View changedView = invocation.getArgument(0);
          final int visibility = invocation.getArgument(1);
          if (changedView == reverseView
              && visibility == View.INVISIBLE
              && triggered.compareAndSet(false, true)) {
            reverseMutator.setVisibility(View.VISIBLE);
          }
          return invocation.callRealMethod();
        };
    stubOnVisibilityChanged(reverseView, showOnSuppress);

    host.decorView.setVisibility(View.INVISIBLE);

    assertTrue(triggered.get());
    assertEquals(View.VISIBLE, reverseView.getVisibility());
    assertTrue(getSurfaceViewBooleanField(reverseView, "mViewVisibility"));
  }

  @Test
  @Config(sdk = 34, shadows = RecordingShadowSurfaceView.class)
  public void foregroundHideAndShowPreservesVisibilityAndRebinds() {
    final ExoPlayer exoPlayer = mock(ExoPlayer.class);
    final TestHost host = createHost();
    final SurfaceView surfaceView =
        (SurfaceView) new PlatformVideoView(host.activity, exoPlayer).getView();
    final RecordingShadowSurfaceView shadow = Shadow.extract(surfaceView);
    final Surface validSurface = createMockSurface(true);
    shadow.setSurface(createMockSurface(false));

    host.mutatorView.addView(surfaceView);
    shadow.setSurface(validSurface);
    host.mutatorView.setVisibility(View.GONE);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());
    assertTrue(getSurfaceViewBooleanField(surfaceView, "mViewVisibility"));

    host.mutatorView.setVisibility(View.VISIBLE);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());
    verify(exoPlayer, times(1)).setVideoSurface(validSurface);
  }

  @Test
  @Config(sdk = 34, shadows = RecordingShadowSurfaceView.class)
  public void setVisibilityToVisibleWhileHiddenAncestorSuppressesAndHandlesDetach() {
    final ExoPlayer exoPlayer = mock(ExoPlayer.class);
    final TestHost host = createHost();
    final SurfaceView surfaceView =
        (SurfaceView) new PlatformVideoView(host.activity, exoPlayer).getView();
    final RecordingShadowSurfaceView shadow = Shadow.extract(surfaceView);
    shadow.setSurface(createMockSurface(false));

    host.mutatorView.addView(surfaceView);
    // Foreground hide keeps an already-mounted VISIBLE surface VISIBLE, even on a no-op
    // setVisibility(VISIBLE).
    host.mutatorView.setVisibility(View.GONE);
    surfaceView.setVisibility(View.VISIBLE);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());
    assertTrue(getSurfaceViewBooleanField(surfaceView, "mViewVisibility"));

    // GONE -> VISIBLE while ancestor is still hidden must stay suppressed (INVISIBLE).
    surfaceView.setVisibility(View.GONE);
    assertEquals(View.GONE, surfaceView.getVisibility());
    surfaceView.setVisibility(View.VISIBLE);
    assertEquals(View.INVISIBLE, surfaceView.getVisibility());
    assertFalse(getSurfaceViewBooleanField(surfaceView, "mViewVisibility"));

    host.mutatorView.setVisibility(View.VISIBLE);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());
    assertTrue(getSurfaceViewBooleanField(surfaceView, "mViewVisibility"));

    // INVISIBLE -> VISIBLE while ancestor is still hidden must stay suppressed (INVISIBLE).
    host.mutatorView.setVisibility(View.GONE);
    surfaceView.setVisibility(View.INVISIBLE);
    assertEquals(View.INVISIBLE, surfaceView.getVisibility());
    surfaceView.setVisibility(View.VISIBLE);
    assertEquals(View.INVISIBLE, surfaceView.getVisibility());
    assertFalse(getSurfaceViewBooleanField(surfaceView, "mViewVisibility"));

    host.mutatorView.setVisibility(View.VISIBLE);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());
    assertTrue(getSurfaceViewBooleanField(surfaceView, "mViewVisibility"));

    // Nested ancestors: revealing the immediate parent while the grandparent stays GONE keeps
    // a GONE -> VISIBLE child suppressed until the grandparent is also shown.
    final FrameLayout grandparent = new FrameLayout(host.activity);
    final FrameLayout parent = new FrameLayout(host.activity);
    grandparent.addView(parent);
    host.flutterView.addView(grandparent);
    final SurfaceView nestedView =
        (SurfaceView) new PlatformVideoView(host.activity, mock(ExoPlayer.class)).getView();
    final RecordingShadowSurfaceView nestedShadow = Shadow.extract(nestedView);
    nestedShadow.setSurface(createMockSurface(false));
    parent.addView(nestedView);
    grandparent.setVisibility(View.GONE);
    parent.setVisibility(View.GONE);
    nestedView.setVisibility(View.GONE);
    parent.setVisibility(View.VISIBLE);
    nestedView.setVisibility(View.VISIBLE);
    assertEquals(View.INVISIBLE, nestedView.getVisibility());
    assertFalse(getSurfaceViewBooleanField(nestedView, "mViewVisibility"));

    grandparent.setVisibility(View.VISIBLE);
    assertEquals(View.VISIBLE, nestedView.getVisibility());
    assertTrue(getSurfaceViewBooleanField(nestedView, "mViewVisibility"));

    // Re-entrant setVisibility(VISIBLE) during super.onDetachedFromWindow() is deferred until
    // super completes, then reconciled to VISIBLE without binding.
    final ExoPlayer detachSuppressedPlayer = mock(ExoPlayer.class);
    final FrameLayout hiddenContainer = new FrameLayout(host.activity);
    hiddenContainer.setVisibility(View.GONE);
    host.flutterView.addView(hiddenContainer);
    final SurfaceView detachSuppressedView =
        (SurfaceView) new PlatformVideoView(host.activity, detachSuppressedPlayer).getView();
    final RecordingShadowSurfaceView detachSuppressedShadow = Shadow.extract(detachSuppressedView);
    detachSuppressedShadow.setSurface(createMockSurface(true));
    hiddenContainer.addView(detachSuppressedView);
    assertEquals(View.INVISIBLE, detachSuppressedView.getVisibility());

    final AtomicInteger visibilityDuringDetach = new AtomicInteger(-1);
    detachSuppressedShadow.onDetachedFromWindowHook =
        () -> {
          detachSuppressedView.setVisibility(View.VISIBLE);
          visibilityDuringDetach.set(detachSuppressedView.getVisibility());
        };
    hiddenContainer.removeView(detachSuppressedView);
    assertEquals(View.INVISIBLE, visibilityDuringDetach.get());
    assertEquals(View.VISIBLE, detachSuppressedView.getVisibility());
    verify(detachSuppressedPlayer, never()).setVideoSurface(any());

    // Re-entrant setVisibility(GONE) during super.onDetachedFromWindow() when not suppressed is
    // still reconciled to GONE after super.onDetachedFromWindow() returns.
    final SurfaceView detachVisibleView =
        (SurfaceView) new PlatformVideoView(host.activity, mock(ExoPlayer.class)).getView();
    final RecordingShadowSurfaceView detachVisibleShadow = Shadow.extract(detachVisibleView);
    detachVisibleShadow.setSurface(createMockSurface(false));
    host.mutatorView.addView(detachVisibleView);
    final AtomicInteger visibilityDuringVisibleDetach = new AtomicInteger(-1);
    detachVisibleShadow.onDetachedFromWindowHook =
        () -> {
          detachVisibleView.setVisibility(View.GONE);
          visibilityDuringVisibleDetach.set(detachVisibleView.getVisibility());
        };
    host.mutatorView.removeView(detachVisibleView);
    assertEquals(View.VISIBLE, visibilityDuringVisibleDetach.get());
    assertEquals(View.GONE, detachVisibleView.getVisibility());
  }

  @Test
  @Config(sdk = Build.VERSION_CODES.P, shadows = RecordingShadowSurfaceView.class)
  public void deferredSurfaceCreatedOnAndroid9SeeksWhenShownOrRecreated() {
    final TestHost host = createHost();

    // Deferred surface survives foreground INVISIBLE ancestor -> binds and seeks once on show.
    final ExoPlayer exoPlayer = mock(ExoPlayer.class);
    when(exoPlayer.getPlayWhenReady()).thenReturn(false);
    when(exoPlayer.getCurrentPosition()).thenReturn(0L);
    final SurfaceView surfaceView =
        (SurfaceView) new PlatformVideoView(host.activity, exoPlayer).getView();
    final RecordingShadowSurfaceView shadow = Shadow.extract(surfaceView);
    shadow.setSurface(createMockSurface(false));
    host.mutatorView.addView(surfaceView);

    host.mutatorView.setVisibility(View.INVISIBLE);
    final Surface deferredSurface = createMockSurface(true);
    shadow.setSurface(deferredSurface);
    getSurfaceCallback(shadow).surfaceCreated(createMockHolder(deferredSurface));
    verify(exoPlayer, never()).setVideoSurface(any());
    verify(exoPlayer, never()).seekTo(anyLong());

    host.mutatorView.setVisibility(View.VISIBLE);
    verify(exoPlayer, times(1)).setVideoSurface(deferredSurface);
    verify(exoPlayer, times(1)).seekTo(1L);

    // Subsequent foreground hide/show without a new surfaceCreated does not re-seek.
    host.mutatorView.setVisibility(View.INVISIBLE);
    host.mutatorView.setVisibility(View.VISIBLE);
    verify(exoPlayer, times(1)).seekTo(anyLong());

    // Deferred surface destroyed before restore clears the pending seek; a post-restoration
    // surfaceCreated then performs the Android 9 first-frame seek at the current position.
    final ExoPlayer destroyedPlayer = mock(ExoPlayer.class);
    when(destroyedPlayer.getPlayWhenReady()).thenReturn(false);
    when(destroyedPlayer.getCurrentPosition()).thenReturn(42L);
    final FrameLayout hiddenMutator = new FrameLayout(host.activity);
    hiddenMutator.setVisibility(View.GONE);
    host.flutterView.addView(hiddenMutator);
    final SurfaceView destroyedView =
        (SurfaceView) new PlatformVideoView(host.activity, destroyedPlayer).getView();
    final RecordingShadowSurfaceView destroyedShadow = Shadow.extract(destroyedView);
    final Surface staleSurface = createMockSurface(true);
    destroyedShadow.setSurface(staleSurface);
    hiddenMutator.addView(destroyedView);

    final SurfaceHolder.Callback destroyedCallback = getSurfaceCallback(destroyedShadow);
    final SurfaceHolder staleHolder = createMockHolder(staleSurface);
    destroyedCallback.surfaceCreated(staleHolder);
    destroyedCallback.surfaceDestroyed(staleHolder);
    verify(destroyedPlayer, never()).seekTo(anyLong());

    final Surface recreatedSurface = createMockSurface(true);
    destroyedShadow.setSurface(recreatedSurface);
    hiddenMutator.setVisibility(View.VISIBLE);
    verify(destroyedPlayer, times(1)).setVideoSurface(recreatedSurface);
    verify(destroyedPlayer, never()).seekTo(anyLong());

    destroyedCallback.surfaceCreated(createMockHolder(recreatedSurface));
    verify(destroyedPlayer, times(1)).seekTo(42L);
  }

  @Test
  @Config(sdk = 34, shadows = RecordingShadowSurfaceView.class)
  public void detachAndReattachResetsVisibilityStateAcrossHiddenAndVisibleCycles() {
    final TestHost host = createHost();
    final SurfaceView surfaceView =
        (SurfaceView) new PlatformVideoView(host.activity, mock(ExoPlayer.class)).getView();
    final RecordingShadowSurfaceView shadow = Shadow.extract(surfaceView);
    shadow.setSurface(createMockSurface(false));

    // Cycle 1: attach under GONE -> suppressed; detach -> restored.
    host.mutatorView.setVisibility(View.GONE);
    host.mutatorView.addView(surfaceView);
    assertEquals(Integer.valueOf(View.INVISIBLE), shadow.visibilityAtAttach);
    assertEquals(View.INVISIBLE, surfaceView.getVisibility());
    host.mutatorView.removeView(surfaceView);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());

    // Cycle 2: re-attach under VISIBLE ancestor in a visible window -> stays VISIBLE across
    // attach and ordinary foreground hide.
    final FrameLayout visibleMutator = new FrameLayout(host.activity);
    host.flutterView.addView(visibleMutator);
    shadow.visibilityAtAttach = null;
    visibleMutator.addView(surfaceView);
    assertEquals(Integer.valueOf(View.VISIBLE), shadow.visibilityAtAttach);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());
    assertTrue(getSurfaceViewBooleanField(surfaceView, "mViewVisibility"));
    visibleMutator.setVisibility(View.GONE);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());
    visibleMutator.removeView(surfaceView);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());

    // Cycle 3: re-attach under GONE ancestor -> suppressed again.
    shadow.visibilityAtAttach = null;
    host.mutatorView.addView(surfaceView);
    assertEquals(Integer.valueOf(View.INVISIBLE), shadow.visibilityAtAttach);
    assertEquals(View.INVISIBLE, surfaceView.getVisibility());
    assertFalse(getSurfaceViewBooleanField(surfaceView, "mViewVisibility"));
    host.mutatorView.removeView(surfaceView);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());

    // Cycle 4: re-attach under VISIBLE ancestor while window is GONE -> hiding ancestor
    // suppresses immediately because isWindowVisible was refreshed on attach.
    final FrameLayout freshVisibleMutator = new FrameLayout(host.activity);
    host.flutterView.addView(freshVisibleMutator);
    host.dispatchWindowVisibility(View.GONE);
    freshVisibleMutator.addView(surfaceView);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());
    freshVisibleMutator.setVisibility(View.GONE);
    assertEquals(View.INVISIBLE, surfaceView.getVisibility());
    assertFalse(getSurfaceViewBooleanField(surfaceView, "mViewVisibility"));
  }

  @Test
  @Config(sdk = Build.VERSION_CODES.P, shadows = RecordingShadowSurfaceView.class)
  public void api28WindowStoppedFalseAfterDecorViewInvisibleDoesNotRequestSurface() {
    final TestHost host = createHost();
    final SurfaceView surfaceView =
        (SurfaceView) new PlatformVideoView(host.activity, mock(ExoPlayer.class)).getView();
    final RecordingShadowSurfaceView shadow = Shadow.extract(surfaceView);
    shadow.setSurface(createMockSurface(false));

    host.mutatorView.addView(surfaceView);
    host.mutatorView.setVisibility(View.GONE);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());

    // Simulate ActivityThread#handleStopActivity -> setStoppedState(true) + DecorView INVISIBLE
    // followed by Activity#performRestart() -> windowStopped(false) while mWindowVisibility is
    // still true (before onWindowVisibilityChanged runs).
    ReflectionHelpers.callInstanceMethod(
        surfaceView, "windowStopped", ClassParameter.from(boolean.class, true));
    host.decorView.setVisibility(View.INVISIBLE);
    assertEquals(View.INVISIBLE, surfaceView.getVisibility());
    assertFalse(getSurfaceViewBooleanField(surfaceView, "mViewVisibility"));
    assertTrue(getSurfaceViewBooleanField(surfaceView, "mWindowVisibility"));

    ReflectionHelpers.callInstanceMethod(
        surfaceView, "windowStopped", ClassParameter.from(boolean.class, false));
    assertEquals(View.INVISIBLE, surfaceView.getVisibility());
    assertFalse(getSurfaceViewBooleanField(surfaceView, "mRequestedVisible"));
  }

  @Test
  @Config(sdk = Build.VERSION_CODES.P, shadows = RecordingShadowSurfaceView.class)
  public void api28HandleSleepingSurfaceDestroyedSuppressesBeforePreQueuedWake() {
    final TestHost host = createHost();
    final ExoPlayer exoPlayer = mock(ExoPlayer.class);
    final SurfaceView surfaceView =
        (SurfaceView) new PlatformVideoView(host.activity, exoPlayer).getView();
    final RecordingShadowSurfaceView shadow = Shadow.extract(surfaceView);
    shadow.setSurface(createMockSurface(false));

    host.mutatorView.addView(surfaceView);
    final Surface activeSurface = createMockSurface(true);
    shadow.setSurface(activeSurface);
    host.mutatorView.setVisibility(View.GONE);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());

    // On API 26-29, ActivityThread#handleSleeping invokes windowStopped(true) and destroys the
    // surface without marking DecorView INVISIBLE or dispatching onWindowVisibilityChanged(GONE).
    // Pre-queue stop and wake on the main looper so a plain View.post() would run behind wake.
    final Handler queue = new Handler(Looper.getMainLooper());
    final List<String> events = new ArrayList<>();
    final Runnable stop =
        () -> {
          events.add("stop");
          ReflectionHelpers.callInstanceMethod(
              surfaceView, "windowStopped", ClassParameter.from(boolean.class, true));
          getSurfaceCallback(shadow).surfaceDestroyed(createMockHolder(activeSurface));
          // Mirror SurfaceView#updateSurface() releasing mSurface in its finally block.
          shadow.setSurface(createMockSurface(false));
          assertEquals(View.VISIBLE, surfaceView.getVisibility());
        };
    final Runnable wake =
        () -> {
          events.add("wake");
          assertEquals(View.INVISIBLE, surfaceView.getVisibility());
          assertFalse(getSurfaceViewBooleanField(surfaceView, "mViewVisibility"));
          assertTrue(getSurfaceViewBooleanField(surfaceView, "mWindowVisibility"));
          ReflectionHelpers.callInstanceMethod(
              surfaceView, "windowStopped", ClassParameter.from(boolean.class, false));
          assertEquals(View.INVISIBLE, surfaceView.getVisibility());
          assertFalse(getSurfaceViewBooleanField(surfaceView, "mRequestedVisible"));
        };
    queue.post(stop);
    queue.post(wake);

    Shadows.shadowOf(Looper.getMainLooper()).idle();
    assertEquals(Arrays.asList("stop", "wake"), events);
    assertEquals(View.INVISIBLE, surfaceView.getVisibility());

    host.mutatorView.setVisibility(View.VISIBLE);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());
    assertTrue(getSurfaceViewBooleanField(surfaceView, "mViewVisibility"));

    final Surface freshSurface = createMockSurface(true);
    shadow.setSurface(freshSurface);
    getSurfaceCallback(shadow).surfaceCreated(createMockHolder(freshSurface));
    verify(exoPlayer, times(1)).setVideoSurface(freshSurface);
  }

  @Test
  @Config(sdk = Build.VERSION_CODES.P, shadows = RecordingShadowSurfaceView.class)
  public void api28HandleSleepingPreQueuedWakeWithFlutterViewToggleStaysSuppressed() {
    final TestHost host = createHost();
    final ExoPlayer exoPlayer = mock(ExoPlayer.class);
    final SurfaceView surfaceView =
        (SurfaceView) new PlatformVideoView(host.activity, exoPlayer).getView();
    final RecordingShadowSurfaceView shadow = Shadow.extract(surfaceView);
    shadow.setSurface(createMockSurface(false));

    host.mutatorView.addView(surfaceView);
    final Surface activeSurface = createMockSurface(true);
    shadow.setSurface(activeSurface);
    host.mutatorView.setVisibility(View.GONE);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());

    final Handler queue = new Handler(Looper.getMainLooper());
    final List<String> events = new ArrayList<>();
    final Runnable stop =
        () -> {
          events.add("stop");
          ReflectionHelpers.callInstanceMethod(
              surfaceView, "windowStopped", ClassParameter.from(boolean.class, true));
          getSurfaceCallback(shadow).surfaceDestroyed(createMockHolder(activeSurface));
          shadow.setSurface(createMockSurface(false));
          assertEquals(View.VISIBLE, surfaceView.getVisibility());
        };
    final Runnable hideFlutterView =
        () -> {
          events.add("hideFlutterView");
          // Front-of-queue reconciliation already suppressed the surface before onStop hides
          // FlutterView.
          assertEquals(View.INVISIBLE, surfaceView.getVisibility());
          host.flutterView.setVisibility(View.GONE);
          assertEquals(View.INVISIBLE, surfaceView.getVisibility());
          assertFalse(getSurfaceViewBooleanField(surfaceView, "mViewVisibility"));
        };
    final Runnable wake =
        () -> {
          events.add("wake");
          ReflectionHelpers.callInstanceMethod(
              surfaceView, "windowStopped", ClassParameter.from(boolean.class, false));
          assertEquals(View.INVISIBLE, surfaceView.getVisibility());
          assertFalse(getSurfaceViewBooleanField(surfaceView, "mRequestedVisible"));
        };
    final Runnable showFlutterView =
        () -> {
          events.add("showFlutterView");
          host.flutterView.setVisibility(View.VISIBLE);
          assertEquals(View.INVISIBLE, surfaceView.getVisibility());
          assertFalse(getSurfaceViewBooleanField(surfaceView, "mViewVisibility"));
        };
    queue.post(stop);
    queue.post(hideFlutterView);
    queue.post(wake);
    queue.post(showFlutterView);

    Shadows.shadowOf(Looper.getMainLooper()).idle();
    assertEquals(Arrays.asList("stop", "hideFlutterView", "wake", "showFlutterView"), events);
    assertEquals(View.INVISIBLE, surfaceView.getVisibility());
    assertFalse(getSurfaceViewBooleanField(surfaceView, "mRequestedVisible"));

    host.mutatorView.setVisibility(View.VISIBLE);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());
    assertTrue(getSurfaceViewBooleanField(surfaceView, "mViewVisibility"));

    final Surface freshSurface = createMockSurface(true);
    shadow.setSurface(freshSurface);
    getSurfaceCallback(shadow).surfaceCreated(createMockHolder(freshSurface));
    verify(exoPlayer, times(1)).setVideoSurface(freshSurface);
  }

  @Test
  @Config(sdk = Build.VERSION_CODES.P, shadows = RecordingShadowSurfaceView.class)
  public void api28HandleSleepingHideAfterTeardownSuppressesAcrossWake() {
    final TestHost host = createHost();
    final ExoPlayer exoPlayer = mock(ExoPlayer.class);
    final SurfaceView surfaceView =
        (SurfaceView) new PlatformVideoView(host.activity, exoPlayer).getView();
    final RecordingShadowSurfaceView shadow = Shadow.extract(surfaceView);
    shadow.setSurface(createMockSurface(false));

    host.mutatorView.addView(surfaceView);
    final Surface activeSurface = createMockSurface(true);
    shadow.setSurface(activeSurface);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());

    // Tear down while both FlutterView and mutatorView are still VISIBLE (DecorView stays VISIBLE).
    ReflectionHelpers.callInstanceMethod(
        surfaceView, "windowStopped", ClassParameter.from(boolean.class, true));
    getSurfaceCallback(shadow).surfaceDestroyed(createMockHolder(activeSurface));
    shadow.setSurface(createMockSurface(false));
    assertEquals(View.VISIBLE, surfaceView.getVisibility());

    // Hiding FlutterView and mutatorView after teardown suppresses immediately rather than being
    // treated as an ordinary foreground hide.
    host.flutterView.setVisibility(View.GONE);
    host.mutatorView.setVisibility(View.GONE);
    assertEquals(View.INVISIBLE, surfaceView.getVisibility());
    assertFalse(getSurfaceViewBooleanField(surfaceView, "mViewVisibility"));

    ReflectionHelpers.callInstanceMethod(
        surfaceView, "windowStopped", ClassParameter.from(boolean.class, false));
    assertEquals(View.INVISIBLE, surfaceView.getVisibility());
    assertFalse(getSurfaceViewBooleanField(surfaceView, "mRequestedVisible"));

    host.flutterView.setVisibility(View.VISIBLE);
    assertEquals(View.INVISIBLE, surfaceView.getVisibility());
    assertFalse(getSurfaceViewBooleanField(surfaceView, "mViewVisibility"));

    host.mutatorView.setVisibility(View.VISIBLE);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());
    final Surface freshSurface = createMockSurface(true);
    shadow.setSurface(freshSurface);
    getSurfaceCallback(shadow).surfaceCreated(createMockHolder(freshSurface));
    verify(exoPlayer, times(1)).setVideoSurface(freshSurface);

    // surfaceCreated() clears the destroyed-surface state, so a later foreground hide stays
    // VISIBLE.
    host.mutatorView.setVisibility(View.GONE);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());
  }

  @Test
  @Config(sdk = Build.VERSION_CODES.P, shadows = RecordingShadowSurfaceView.class)
  public void api28HandleSleepingHideDuringSurfaceDestroyedDefersSuppressionBeforeWake() {
    final TestHost host = createHost();
    final SurfaceView surfaceView =
        (SurfaceView) new PlatformVideoView(host.activity, mock(ExoPlayer.class)).getView();
    final RecordingShadowSurfaceView shadow = Shadow.extract(surfaceView);
    shadow.setSurface(createMockSurface(false));

    host.mutatorView.addView(surfaceView);
    final Surface activeSurface = createMockSurface(true);
    shadow.setSurface(activeSurface);

    final Handler queue = new Handler(Looper.getMainLooper());
    final List<String> events = new ArrayList<>();
    final Runnable stop =
        () -> {
          events.add("stop");
          ReflectionHelpers.callInstanceMethod(
              surfaceView, "windowStopped", ClassParameter.from(boolean.class, true));
          getSurfaceCallback(shadow).surfaceDestroyed(createMockHolder(activeSurface));
          // Simulate a subsequent callback hiding the ancestor while holder.surface is still valid
          // before SurfaceView#updateSurface() releases it in its finally block.
          host.mutatorView.setVisibility(View.GONE);
          assertEquals(View.VISIBLE, surfaceView.getVisibility());
          shadow.setSurface(createMockSurface(false));
        };
    final Runnable wake =
        () -> {
          events.add("wake");
          assertEquals(View.INVISIBLE, surfaceView.getVisibility());
          ReflectionHelpers.callInstanceMethod(
              surfaceView, "windowStopped", ClassParameter.from(boolean.class, false));
          assertFalse(getSurfaceViewBooleanField(surfaceView, "mRequestedVisible"));
        };
    queue.post(stop);
    queue.post(wake);

    Shadows.shadowOf(Looper.getMainLooper()).idle();
    assertEquals(Arrays.asList("stop", "wake"), events);
    assertEquals(View.INVISIBLE, surfaceView.getVisibility());
  }

  @Test
  @Config(sdk = Build.VERSION_CODES.P, shadows = RecordingShadowSurfaceView.class)
  public void api28HandleSleepingShowThenRehideBeforeWakeResuppresses() {
    final TestHost host = createHost();
    final ExoPlayer exoPlayer = mock(ExoPlayer.class);
    final SurfaceView surfaceView =
        (SurfaceView) new PlatformVideoView(host.activity, exoPlayer).getView();
    final RecordingShadowSurfaceView shadow = Shadow.extract(surfaceView);
    shadow.setSurface(createMockSurface(false));

    host.mutatorView.addView(surfaceView);
    final Surface activeSurface = createMockSurface(true);
    shadow.setSurface(activeSurface);
    host.mutatorView.setVisibility(View.GONE);

    ReflectionHelpers.callInstanceMethod(
        surfaceView, "windowStopped", ClassParameter.from(boolean.class, true));
    getSurfaceCallback(shadow).surfaceDestroyed(createMockHolder(activeSurface));
    shadow.setSurface(createMockSurface(false));
    Shadows.shadowOf(Looper.getMainLooper()).idle();
    assertEquals(View.INVISIBLE, surfaceView.getVisibility());

    // Showing the ancestor clears suppression without clearing destroyed-surface state when no
    // surfaceCreated() occurs, so re-hiding before wake immediately re-suppresses.
    host.mutatorView.setVisibility(View.VISIBLE);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());
    assertTrue(getSurfaceViewBooleanField(surfaceView, "mViewVisibility"));

    host.mutatorView.setVisibility(View.GONE);
    assertEquals(View.INVISIBLE, surfaceView.getVisibility());
    assertFalse(getSurfaceViewBooleanField(surfaceView, "mViewVisibility"));

    ReflectionHelpers.callInstanceMethod(
        surfaceView, "windowStopped", ClassParameter.from(boolean.class, false));
    assertEquals(View.INVISIBLE, surfaceView.getVisibility());
    assertFalse(getSurfaceViewBooleanField(surfaceView, "mRequestedVisible"));

    host.mutatorView.setVisibility(View.VISIBLE);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());
    final Surface freshSurface = createMockSurface(true);
    shadow.setSurface(freshSurface);
    getSurfaceCallback(shadow).surfaceCreated(createMockHolder(freshSurface));
    verify(exoPlayer, times(1)).setVideoSurface(freshSurface);
  }

  @Test
  @Config(sdk = Build.VERSION_CODES.P, shadows = RecordingShadowSurfaceView.class)
  public void api28HandleSleepingRehideAfterTeardownPreservesCallerRequestedVisibility() {
    final TestHost host = createHost();
    final SurfaceView surfaceView =
        (SurfaceView) new PlatformVideoView(host.activity, mock(ExoPlayer.class)).getView();
    final RecordingShadowSurfaceView shadow = Shadow.extract(surfaceView);
    shadow.setSurface(createMockSurface(false));

    host.mutatorView.addView(surfaceView);
    final Surface activeSurface = createMockSurface(true);
    shadow.setSurface(activeSurface);

    ReflectionHelpers.callInstanceMethod(
        surfaceView, "windowStopped", ClassParameter.from(boolean.class, true));
    getSurfaceCallback(shadow).surfaceDestroyed(createMockHolder(activeSurface));
    shadow.setSurface(createMockSurface(false));

    surfaceView.setVisibility(View.GONE);
    host.mutatorView.setVisibility(View.GONE);
    assertEquals(View.GONE, surfaceView.getVisibility());

    host.mutatorView.setVisibility(View.VISIBLE);
    assertEquals(View.GONE, surfaceView.getVisibility());

    host.mutatorView.setVisibility(View.GONE);
    assertEquals(View.GONE, surfaceView.getVisibility());

    surfaceView.setVisibility(View.VISIBLE);
    assertEquals(View.INVISIBLE, surfaceView.getVisibility());
    ReflectionHelpers.callInstanceMethod(
        surfaceView, "windowStopped", ClassParameter.from(boolean.class, false));
    assertFalse(getSurfaceViewBooleanField(surfaceView, "mRequestedVisible"));

    host.mutatorView.setVisibility(View.VISIBLE);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());
  }

  @Test
  @Config(sdk = 34, shadows = RecordingShadowSurfaceView.class)
  public void surfaceCreatedCancelsPendingSurfaceDestroyedSuppressionCallback() {
    final TestHost host = createHost();
    final ExoPlayer exoPlayer = mock(ExoPlayer.class);
    final SurfaceView surfaceView =
        (SurfaceView) new PlatformVideoView(host.activity, exoPlayer).getView();
    final RecordingShadowSurfaceView shadow = Shadow.extract(surfaceView);
    final Surface activeSurface = createMockSurface(true);
    shadow.setSurface(activeSurface);

    host.mutatorView.addView(surfaceView);
    reset(exoPlayer);
    host.mutatorView.setVisibility(View.GONE);

    getSurfaceCallback(shadow).surfaceDestroyed(createMockHolder(activeSurface));
    final Handler mainHandler = ReflectionHelpers.getField(surfaceView, "mainHandler");
    final Runnable suppressRunnable =
        ReflectionHelpers.getField(surfaceView, "suppressAfterSurfaceDestroyed");
    assertTrue(mainHandler.hasCallbacks(suppressRunnable));

    // Keep holder.surface invalid so the !holder.surface.isValid check inside the runnable cannot
    // mask a failure to remove the pending callback.
    final Surface invalidSurface = createMockSurface(false);
    shadow.setSurface(invalidSurface);
    getSurfaceCallback(shadow).surfaceCreated(createMockHolder(invalidSurface));
    assertFalse(mainHandler.hasCallbacks(suppressRunnable));

    Shadows.shadowOf(Looper.getMainLooper()).idle();
    assertEquals(View.VISIBLE, surfaceView.getVisibility());
    verify(exoPlayer, never()).setVideoSurface(any());
  }

  @Test
  @Config(sdk = Build.VERSION_CODES.P, shadows = RecordingShadowSurfaceView.class)
  public void surfaceCreatedWhileWindowHiddenDoesNotBindOrSeekWithoutHiddenAncestor() {
    final TestHost host = createHost();
    final ExoPlayer exoPlayer = mock(ExoPlayer.class);
    when(exoPlayer.getPlayWhenReady()).thenReturn(false);
    when(exoPlayer.getCurrentPosition()).thenReturn(17L);
    final SurfaceView surfaceView =
        (SurfaceView) new PlatformVideoView(host.activity, exoPlayer).getView();
    final RecordingShadowSurfaceView shadow = Shadow.extract(surfaceView);
    shadow.setSurface(createMockSurface(false));

    host.mutatorView.addView(surfaceView);
    host.dispatchWindowVisibility(View.GONE);
    assertEquals(View.VISIBLE, host.decorView.getVisibility());
    assertEquals(View.VISIBLE, surfaceView.getVisibility());

    final Surface hiddenWindowSurface = createMockSurface(true);
    shadow.setSurface(hiddenWindowSurface);
    getSurfaceCallback(shadow).surfaceCreated(createMockHolder(hiddenWindowSurface));
    assertEquals(View.VISIBLE, surfaceView.getVisibility());
    verify(exoPlayer, never()).setVideoSurface(any());
    verify(exoPlayer, never()).seekTo(anyLong());

    host.dispatchWindowVisibility(View.VISIBLE);
    final Surface resumedSurface = createMockSurface(true);
    shadow.setSurface(resumedSurface);
    getSurfaceCallback(shadow).surfaceCreated(createMockHolder(resumedSurface));
    verify(exoPlayer, never()).setVideoSurface(hiddenWindowSurface);
    verify(exoPlayer, times(1)).setVideoSurface(resumedSurface);
    verify(exoPlayer, times(1)).seekTo(17L);
  }

  @Test
  @Config(sdk = 34, shadows = RecordingShadowSurfaceView.class)
  public void reentrantDetachDuringWindowVisibleDoesNotRestoreMWindowVisibility() throws Exception {
    final TestHost host = createHost();
    final PlatformVideoView platformView =
        new PlatformVideoView(host.activity, mock(ExoPlayer.class));
    final SurfaceView surfaceView = spySurfaceView(platformView);
    final RecordingShadowSurfaceView shadow = Shadow.extract(surfaceView);
    shadow.setSurface(createMockSurface(false));

    host.mutatorView.addView(surfaceView);
    host.mutatorView.setVisibility(View.GONE);
    assertEquals(View.VISIBLE, surfaceView.getVisibility());
    ReflectionHelpers.setField(surfaceView, "mWindowVisibility", false);
    shadow.windowVisibilitySnapshots.clear();

    final AtomicBoolean detached = new AtomicBoolean(false);
    final Answer<Object> detachOnSuppress =
        invocation -> {
          final View changedView = invocation.getArgument(0);
          final int visibility = invocation.getArgument(1);
          if (changedView == surfaceView
              && visibility == View.INVISIBLE
              && detached.compareAndSet(false, true)) {
            host.mutatorView.removeView(surfaceView);
          }
          return invocation.callRealMethod();
        };
    stubOnVisibilityChanged(surfaceView, detachOnSuppress);

    host.dispatchWindowVisibility(View.VISIBLE);

    assertTrue(detached.get());
    assertFalse(surfaceView.isAttachedToWindow());
    assertEquals(View.VISIBLE, surfaceView.getVisibility());
    assertEquals(1, shadow.windowVisibilitySnapshots.size());
    assertEquals(View.GONE, shadow.windowVisibilitySnapshots.get(0).windowVisibility);
    assertFalse(getSurfaceViewBooleanField(surfaceView, "mWindowVisibility"));
    assertFalse(getSurfaceViewBooleanField(surfaceView, "mRequestedVisible"));
  }

  private static SurfaceView spySurfaceView(PlatformVideoView platformView) throws Exception {
    final Field field = PlatformVideoView.class.getDeclaredField("surfaceView");
    field.setAccessible(true);
    final SurfaceView spyView = spy((SurfaceView) platformView.getView());
    field.set(platformView, spyView);
    // Keep the shared Robolectric shadow's @RealObject pointed at the spy copy so @Direct calls
    // mutate fields on spyView rather than the discarded pre-spy instance.
    final RecordingShadowSurfaceView shadow = Shadow.extract(spyView);
    ReflectionHelpers.setField(shadow, "realSurfaceView", spyView);
    return spyView;
  }

  private static void stubOnVisibilityChanged(SurfaceView spyView, Answer<Object> answer)
      throws Exception {
    final Method onVisibilityChanged =
        View.class.getDeclaredMethod("onVisibilityChanged", View.class, int.class);
    onVisibilityChanged.setAccessible(true);
    onVisibilityChanged.invoke(doAnswer(answer).when(spyView), any(), anyInt());
  }

  private static Surface createMockSurface(boolean valid) {
    final Surface surface = mock(Surface.class);
    when(surface.isValid()).thenReturn(valid);
    return surface;
  }

  private static SurfaceHolder createMockHolder(Surface surface) {
    final SurfaceHolder holder = mock(SurfaceHolder.class);
    when(holder.getSurface()).thenReturn(surface);
    return holder;
  }

  private static SurfaceHolder.Callback getSurfaceCallback(RecordingShadowSurfaceView shadow) {
    return shadow.getFakeSurfaceHolder().getCallbacks().iterator().next();
  }

  private static boolean getSurfaceViewBooleanField(SurfaceView surfaceView, String fieldName) {
    return Boolean.TRUE.equals(ReflectionHelpers.getField(surfaceView, fieldName));
  }

  private static final class TestHost implements AutoCloseable {
    final ActivityController<Activity> controller;
    final Activity activity;
    final ViewGroup decorView;
    final FrameLayout flutterView;
    final FrameLayout mutatorView;

    TestHost() {
      controller = ActivityController.of(new Activity()).setup();
      activity = controller.get();
      decorView = (ViewGroup) activity.getWindow().getDecorView();
      final ViewParent rootParent = decorView.getParent();
      assertNotNull(rootParent);
      assertFalse(rootParent instanceof View);
      flutterView = new FrameLayout(activity);
      mutatorView = new FrameLayout(activity);
      flutterView.addView(mutatorView);
      activity.setContentView(flutterView);
      assertEquals(View.VISIBLE, decorView.getVisibility());
      // Robolectric's ActivityController.setup() leaves mAttachInfo.mWindowVisibility GONE until
      // a window visibility traversal; match a visible foreground Activity window.
      dispatchWindowVisibility(View.VISIBLE);
      assertEquals(View.VISIBLE, decorView.getWindowVisibility());
    }

    void dispatchWindowVisibility(int visibility) {
      final Object attachInfo = ReflectionHelpers.getField(decorView, "mAttachInfo");
      if (attachInfo != null) {
        ReflectionHelpers.setField(attachInfo, "mWindowVisibility", visibility);
      }
      decorView.dispatchWindowVisibilityChanged(visibility);
    }

    @Override
    public void close() {
      controller.close();
    }
  }

  private static final class WindowVisibilitySnapshot {
    final int windowVisibility;
    final int viewVisibilityBeforeSuper;
    final boolean mViewVisibilityBeforeSuper;

    WindowVisibilitySnapshot(
        int windowVisibility, int viewVisibilityBeforeSuper, boolean mViewVisibilityBeforeSuper) {
      this.windowVisibility = windowVisibility;
      this.viewVisibilityBeforeSuper = viewVisibilityBeforeSuper;
      this.mViewVisibilityBeforeSuper = mViewVisibilityBeforeSuper;
    }
  }

  @Implements(SurfaceView.class)
  public static class RecordingShadowSurfaceView extends ShadowSurfaceView {
    @RealObject private SurfaceView realSurfaceView;

    private Surface surface;
    Integer visibilityAtAttach;
    final List<WindowVisibilitySnapshot> windowVisibilitySnapshots = new ArrayList<>();
    Runnable onDetachedFromWindowHook;

    private final FakeSurfaceHolder fakeHolder =
        new FakeSurfaceHolder() {
          @Override
          public Surface getSurface() {
            return surface;
          }
        };

    void setSurface(Surface surface) {
      this.surface = surface;
    }

    @Override
    @Implementation
    protected void onAttachedToWindow() {
      visibilityAtAttach = realSurfaceView.getVisibility();
      ReflectionHelpers.setField(
          realSurfaceView, "mViewVisibility", visibilityAtAttach == View.VISIBLE);
    }

    @Implementation
    protected void onDetachedFromWindow() {
      if (onDetachedFromWindowHook != null) {
        onDetachedFromWindowHook.run();
      }
      reflector(SurfaceViewReflector.class, realSurfaceView).onDetachedFromWindow();
    }

    @Implementation
    protected void onWindowVisibilityChanged(int visibility) {
      windowVisibilitySnapshots.add(
          new WindowVisibilitySnapshot(
              visibility,
              realSurfaceView.getVisibility(),
              getSurfaceViewBooleanField(realSurfaceView, "mViewVisibility")));
      reflector(SurfaceViewReflector.class, realSurfaceView).onWindowVisibilityChanged(visibility);
    }

    @Override
    @Implementation
    protected SurfaceHolder getHolder() {
      return fakeHolder;
    }

    @Override
    public FakeSurfaceHolder getFakeSurfaceHolder() {
      return fakeHolder;
    }

    @ForType(SurfaceView.class)
    interface SurfaceViewReflector {
      @Direct
      void onDetachedFromWindow();

      @Direct
      void onWindowVisibilityChanged(int visibility);
    }
  }
}
