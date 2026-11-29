package com.example

import android.content.Context
import android.view.ActionMode
import android.view.Menu
import android.view.MenuInflater
import android.view.View
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ActionModeLifecycleTest {

    private class FakeFloatingActionMode : ActionMode() {
        var finishCallCount = 0
        var invalidateCount = 0

        override fun getType(): Int = TYPE_FLOATING
        override fun setTitle(title: CharSequence?) {}
        override fun setTitle(resId: Int) {}
        override fun setSubtitle(subtitle: CharSequence?) {}
        override fun setSubtitle(resId: Int) {}
        override fun setCustomView(view: View?) {}
        override fun invalidate() { invalidateCount++ }
        override fun finish() { finishCallCount++ }
        override fun getMenu(): Menu? = null
        override fun getTitle(): CharSequence? = null
        override fun getSubtitle(): CharSequence? = null
        override fun getCustomView(): View? = null
        override fun getMenuInflater(): MenuInflater? = null
    }

    @Test
    fun `activity tracks floating action mode and never calls finish twice after already finished`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        val activity = controller.get()
        val fakeMode = FakeFloatingActionMode()

        activity.onActionModeStarted(fakeMode)
        assertSame(fakeMode, activity.activeFloatingActionMode)

        // Simulate system/DecorView finishing the floating ActionMode
        activity.onActionModeFinished(fakeMode)
        assertNull(activity.activeFloatingActionMode)

        // Subsequent lifecycle cleanups must be safe no-ops without touching fakeMode.finish()
        assertFalse(activity.finishActiveFloatingActionModeIfNeeded())
        assertEquals(0, fakeMode.finishCallCount)
    }

    @Test
    fun `activity finishes active floating action mode once on window focus loss or pause`() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        val activity = controller.get()
        val fakeMode = FakeFloatingActionMode()

        activity.onActionModeStarted(fakeMode)
        assertSame(fakeMode, activity.activeFloatingActionMode)

        activity.onWindowFocusChanged(false)
        assertNull(activity.activeFloatingActionMode)
        assertEquals(1, fakeMode.finishCallCount)

        // Pause after focus loss does not call finish() again
        controller.pause()
        assertEquals(1, fakeMode.finishCallCount)
    }

    @Test
    fun `safe text toolbar skips finish when tracked floating mode was already cleared`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fakeMode = FakeFloatingActionMode()
        var trackedMode: ActionMode? = fakeMode

        val hostView = object : View(context) {
            override fun startActionMode(callback: ActionMode.Callback?, type: Int): ActionMode {
                return fakeMode
            }
        }

        val toolbar = SafeFloatingTextToolbar(
            view = hostView,
            trackViaActivity = true,
            activeFloatingModeProvider = { trackedMode },
            onClearTrackedFloatingMode = { mode ->
                if (mode == null || mode === trackedMode) {
                    trackedMode = null
                }
            }
        )

        toolbar.showMenu(
            rect = Rect(0f, 0f, 100f, 40f),
            onCopyRequested = {},
            onPasteRequested = null,
            onCutRequested = null,
            onSelectAllRequested = null
        )
        assertEquals(TextToolbarStatus.Shown, toolbar.status)

        // Simulate DecorView destroying the floating mode externally first
        trackedMode = null
        toolbar.hide()

        assertEquals(TextToolbarStatus.Hidden, toolbar.status)
        assertEquals(0, fakeMode.finishCallCount)
    }

    @Test
    fun `safe text toolbar finishes active floating mode exactly once when still active`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fakeMode = FakeFloatingActionMode()
        var trackedMode: ActionMode? = fakeMode

        val hostView = object : View(context) {
            override fun startActionMode(callback: ActionMode.Callback?, type: Int): ActionMode {
                return fakeMode
            }
        }

        val toolbar = SafeFloatingTextToolbar(
            view = hostView,
            trackViaActivity = true,
            activeFloatingModeProvider = { trackedMode },
            onClearTrackedFloatingMode = { mode ->
                if (mode == null || mode === trackedMode) {
                    trackedMode = null
                }
            }
        )

        toolbar.showMenu(
            rect = Rect(0f, 0f, 100f, 40f),
            onCopyRequested = {},
            onPasteRequested = {},
            onCutRequested = null,
            onSelectAllRequested = null
        )
        assertTrue(toolbar.status == TextToolbarStatus.Shown)

        toolbar.hide()
        toolbar.hide()

        assertEquals(TextToolbarStatus.Hidden, toolbar.status)
        assertNull(trackedMode)
        assertEquals(1, fakeMode.finishCallCount)
    }
}
