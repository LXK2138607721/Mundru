package com.lumina.cleaner

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class PendingDeleteRecoveryTest {
    @Test
    fun restoredDeleteWithoutAResultUnlocksAfterReturningToTheForeground() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val application = context.applicationContext as Application
        val busyField = MainActivity::class.java.getDeclaredField("deletionBusy").apply { isAccessible = true }
        val original = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        val restored = AtomicReference<Activity>()
        val resumed = CountDownLatch(1)
        val callbacks = object : Application.ActivityLifecycleCallbacks {
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {
                if (activity === original) {
                    val syntheticUri = "content://media/external/images/media/9223372036854775807"
                    outState.putStringArrayList("mundru_pending_delete_uris", arrayListOf(syntheticUri))
                    outState.putString("mundru_pending_delete_key", "instrumentation-unreturned-delete")
                }
            }

            override fun onActivityResumed(activity: Activity) {
                if (activity is MainActivity && activity !== original && restored.compareAndSet(null, activity)) {
                    resumed.countDown()
                }
            }

            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }
        try {
            instrumentation.runOnMainSync {
                application.registerActivityLifecycleCallbacks(callbacks)
                original.recreate()
            }
            assertTrue("Activity did not resume after recreation", resumed.await(8, TimeUnit.SECONDS))
            var busy = false
            instrumentation.runOnMainSync { busy = busyField.getBoolean(restored.get()) }
            assertTrue("The restored request should initially be pending", busy)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
            while (busy && System.nanoTime() < deadline) {
                Thread.sleep(150)
                instrumentation.runOnMainSync { busy = busyField.getBoolean(restored.get()) }
            }
            assertFalse("An orphaned system delete should stop blocking the page", busy)
        } finally {
            instrumentation.runOnMainSync {
                application.unregisterActivityLifecycleCallbacks(callbacks)
                (restored.get() ?: original).finish()
            }
        }
    }
}

