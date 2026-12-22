package com.anon.sky.control.accessibility

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent

/**
 * User-enabled accessibility bridge.
 *
 * This first milestone intentionally observes lifecycle/window events only.
 * Gesture and node actions will be added behind an explicit task/permission layer.
 */
class SkyAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        AccessibilityRuntime.isConnected = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // No screen text or personal content is collected in the foundation build.
        // Task-scoped inspection will be implemented in a later milestone.
    }

    override fun onInterrupt() {
        // Android may interrupt accessibility feedback at any time.
    }

    override fun onDestroy() {
        AccessibilityRuntime.isConnected = false
        super.onDestroy()
    }
}

object AccessibilityRuntime {
    @Volatile
    var isConnected: Boolean = false
        internal set
}
