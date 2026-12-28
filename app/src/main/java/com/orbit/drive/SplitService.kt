package com.orbit.drive

import android.accessibilityservice.AccessibilityService
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent

/**
 * Up to Android 12 only an accessibility service may ask the system to divide the screen. That is all this one does: it hears that the
 * navigation app came to the front (only the apps named in res/xml/split.xml), and it never sees what is on the screen.
 */
class SplitService : AccessibilityService() {
    companion object {
        var inst: SplitService? = null
            private set
        /** The navigation app that came to the front last, and when. */
        var front = ""
            private set
        var frontAt = 0L
            private set

        /** The same as the unit's own split-screen button: divides the screen, or ends the division. */
        fun toggle(): Boolean = try { inst?.performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN) == true } catch (e: Exception) { false }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        inst = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        front = event.packageName?.toString() ?: return
        frontAt = SystemClock.elapsedRealtime()
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        if (inst === this) inst = null
        super.onDestroy()
    }
}
