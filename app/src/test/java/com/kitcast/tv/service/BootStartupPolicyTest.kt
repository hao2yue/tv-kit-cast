package com.kitcast.tv.service

import com.kitcast.tv.service.BootStartupPolicy.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BootStartupPolicyTest {

    @Test
    fun primaryBootOnApi19StartsAndSchedulesWatchdog() {
        val d = BootStartupPolicy.decide(
            action = "android.intent.action.BOOT_COMPLETED",
            autoStartEnabled = true,
            serviceRunning = false,
            sdkInt = 19
        )
        assertEquals(Decision.START_AND_SCHEDULE_WATCHDOG, d)
        assertTrue(BootStartupPolicy.isPrimaryBootAction("android.intent.action.BOOT_COMPLETED"))
    }

    @Test
    fun primaryBootOnApi34StartsWithoutBackgroundWatchdog() {
        val d = BootStartupPolicy.decide(
            action = "android.intent.action.BOOT_COMPLETED",
            autoStartEnabled = true,
            serviceRunning = false,
            sdkInt = 34
        )
        assertEquals(Decision.START_ONLY, d)
    }

    @Test
    fun connectivityFallbackStartsOnApi19WhenServiceStopped() {
        val d = BootStartupPolicy.decide(
            action = "android.net.conn.CONNECTIVITY_CHANGE",
            autoStartEnabled = true,
            serviceRunning = false,
            sdkInt = 19
        )
        assertEquals(Decision.START_AND_SCHEDULE_WATCHDOG, d)
        assertFalse(BootStartupPolicy.isPrimaryBootAction("android.net.conn.CONNECTIVITY_CHANGE"))
    }

    @Test
    fun connectivityFallbackSkipsWhenAlreadyRunning() {
        val d = BootStartupPolicy.decide(
            action = "android.net.conn.CONNECTIVITY_CHANGE",
            autoStartEnabled = true,
            serviceRunning = true,
            sdkInt = 19
        )
        assertEquals(Decision.SKIP_ALREADY_RUNNING, d)
    }

    @Test
    fun connectivityFallbackSkipsOnApi31Plus() {
        val d = BootStartupPolicy.decide(
            action = "android.net.conn.CONNECTIVITY_CHANGE",
            autoStartEnabled = true,
            serviceRunning = false,
            sdkInt = 31
        )
        assertEquals(Decision.SKIP_UNSUPPORTED_API, d)
    }

    @Test
    fun watchdogRestartsStoppedServiceWithoutReschedulingLoop() {
        val stopped = BootStartupPolicy.decide(
            action = BootStartupPolicy.ACTION_BOOT_WATCHDOG,
            autoStartEnabled = true,
            serviceRunning = false,
            sdkInt = 19
        )
        assertEquals(Decision.START_ONLY, stopped)

        val running = BootStartupPolicy.decide(
            action = BootStartupPolicy.ACTION_BOOT_WATCHDOG,
            autoStartEnabled = true,
            serviceRunning = true,
            sdkInt = 19
        )
        assertEquals(Decision.SKIP_ALREADY_RUNNING, running)
    }

    @Test
    fun disabledAutoStartSkipsAllActions() {
        assertEquals(
            Decision.SKIP_DISABLED,
            BootStartupPolicy.decide("android.intent.action.BOOT_COMPLETED", false, false, 19)
        )
        assertEquals(
            Decision.SKIP_DISABLED,
            BootStartupPolicy.decide("android.net.conn.CONNECTIVITY_CHANGE", false, false, 19)
        )
    }

    @Test
    fun unknownOrNullActionIsSkipped() {
        assertEquals(
            Decision.SKIP_UNKNOWN_ACTION,
            BootStartupPolicy.decide(null, true, false, 19)
        )
        assertEquals(
            Decision.SKIP_UNKNOWN_ACTION,
            BootStartupPolicy.decide("com.example.UNKNOWN", true, false, 19)
        )
    }
}
