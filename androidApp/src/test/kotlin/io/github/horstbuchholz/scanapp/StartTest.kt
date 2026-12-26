package io.github.horstbuchholz.scanapp

import androidx.lifecycle.Lifecycle
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The app starts, draws its first screen and survives being recreated. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StartTest {
    @Test
    fun starts() {
        Robolectric.buildActivity(MainActivity::class.java).use { activity ->
            activity.setup().visible().recreate()
            assertEquals(Lifecycle.State.RESUMED, activity.get().lifecycle.currentState)
        }
    }
}
