package com.example

import android.os.Trace
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/**
 * Compose emits a very large number of trace sections while Robolectric measures UI.
 * Robolectric's Trace shadow retains those sections in memory; long UI suites can
 * exhaust the test JVM even when the application itself is not leaking memory.
 *
 * These tests verify visible UI behavior, not Android systrace output, so tracing
 * is intentionally a no-op in the affected Robolectric suites.
 */
@Implements(Trace::class)
class NoOpComposeTraceShadow {
    companion object {
        @Implementation
        @JvmStatic
        fun beginSection(sectionName: String?) = Unit

        @Implementation
        @JvmStatic
        fun endSection() = Unit
    }
}
