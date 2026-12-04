package org.pqvault.app

import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ClipboardLifecycleTest {
    @Test fun unavailableCleanupSurvivesActivityFinishAndRetriesInANewViewModel() {
        assumeTrue(Build.VERSION.SDK_INT >= 29) // Focus-restricted clipboard access.
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        var marker: String? = null
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            instrumentation.waitForIdleSync()
            scenario.onActivity {
                assertTrue(AndroidPasswordClipboard.get(context).copy("lifecycle-test-only".toByteArray()))
                marker = clipboard.primaryClipDescription!!.extras!!.getString(AndroidPasswordClipboard.OWNER_MARKER)
                assertNotNull(marker)
            }
        } // Finishes Activity, clears its ViewModel and removes foreground clipboard access.
        SystemClock.sleep(30_100) // Allows the real Handler cleanup attempt while backgrounded.
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val deadline = SystemClock.elapsedRealtime() + 5_000
            var cleared = false
            while (!cleared && SystemClock.elapsedRealtime() < deadline) {
                instrumentation.waitForIdleSync()
                scenario.onActivity {
                    cleared = clipboard.primaryClipDescription?.extras
                        ?.getString(AndroidPasswordClipboard.OWNER_MARKER) != marker
                }
                if (!cleared) SystemClock.sleep(50)
            }
            assertTrue("new ViewModel did not retry the old pending clipboard cleanup", cleared)
        }
    }
}
