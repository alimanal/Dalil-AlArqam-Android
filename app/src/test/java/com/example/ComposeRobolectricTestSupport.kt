package com.example

import android.view.Choreographer

/**
 * Resets Compose's cached main Choreographer between Robolectric Compose tests.
 *
 * Robolectric can retain AndroidUiDispatcher's Choreographer across test sandboxes.
 * The stale dispatcher then accumulates frame callbacks, making Compose tests progressively
 * slower and eventually exhausting the test JVM heap.
 *
 * Keep this test-only workaround isolated from production code.
 */
internal fun resetComposeMainChoreographerForRobolectric() {
    val classLoader = Thread.currentThread().contextClassLoader
        ?: error("Test context class loader is unavailable")
    val dispatcherClass = classLoader.loadClass("androidx.compose.ui.platform.AndroidUiDispatcher")
    val companion = dispatcherClass.getDeclaredField("Companion")
        .apply { isAccessible = true }
        .get(null)
    val mainContext = companion.javaClass.getDeclaredMethod("getMain")
        .apply { isAccessible = true }
        .invoke(companion)
    val combinedContextClass = classLoader.loadClass("kotlin.coroutines.CombinedContext")
    val dispatcher = combinedContextClass.getDeclaredField("element")
        .apply { isAccessible = true }
        .get(mainContext)
    dispatcherClass.getDeclaredField("choreographer")
        .apply { isAccessible = true }
        .set(dispatcher, Choreographer.getInstance())
}
