package app.margent.core

import kotlin.test.Test
import kotlin.test.assertNull

/** Guards the module boundary: `:core` must build and test without any Android classes. */
class NoAndroidOnClasspathTest {
    private fun load(name: String): Class<*>? =
        try {
            Class.forName(name)
        } catch (_: ClassNotFoundException) {
            null
        }

    @Test
    fun androidFrameworkIsNotOnTheClasspath() {
        assertNull(load("android.os.Build"), "android.* must not be reachable from :core")
    }

    @Test
    fun androidxIsNotOnTheClasspath() {
        assertNull(load("androidx.annotation.NonNull"), "androidx.* must not be reachable from :core")
    }
}
