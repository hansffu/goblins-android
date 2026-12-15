package io.github.hansffu.goblins

import android.app.Notification
import android.app.NotificationManager
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import io.github.hansffu.goblins.notifications.Category
import io.github.hansffu.goblins.notifications.Shade
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

// Run separately with the seeded mock, all child channels enabled, and
// catch-up first enabled, then disabled. Capture the system event log too.
class NotificationGroupingTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as GoblinsApplication
    private val system = app.getSystemService(NotificationManager::class.java)

    private fun rows(group: String) = system.activeNotifications.map { it.notification }
        .filter { (it.group == group || group == "stale" && it.group?.startsWith("stale:") == true) && it.flags and Notification.FLAG_GROUP_SUMMARY == 0 }

    private suspend fun awaitRows(desk: Int, lab: Int, stale: Int = 0) {
        withTimeout(10_000) {
            while (rows("desk").size != desk || rows("lab").size != lab || rows("stale").size != stale) delay(100)
        }
    }

    private suspend fun inspect(stage: String, groups: List<String>): Boolean {
        Log.i("GoblinsGrouping", stage)
        // Leave time for SystemUI to regroup and for the external dump.
        delay(if (InstrumentationRegistry.getArguments().getString("captureGroups") == "true") 6000L else 4500L)
        val active = system.activeNotifications
        val aggregated = active.any { it.groupKey.contains("Aggregate_") }
        for (group in groups) {
            val row = rows(group).single()
            val header = active.single { it.tag == "group:${row.group}" }.notification
            assertEquals(Notification.GROUP_ALERT_CHILDREN, header.groupAlertBehavior)
            assertTrue(header.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
            assertEquals(Notification.GROUP_ALERT_SUMMARY, row.groupAlertBehavior)
        }
        return aggregated
    }

    // Run after the Questions channel is blocked and the app is relaunched.
    @Test fun twoRestoredSingletonsHaveSilentHeaders() = runBlocking {
        assumeTrue(system.areNotificationsEnabled() && Category.QUESTIONS !in Shade(app).enabled())
        awaitRows(1, 1)
        assertFalse(inspect("restored singletons", listOf("desk", "lab")))
    }

    @Test fun shrinkingGroupAndStaleNoticeStaySilent() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("captureGroups") == "true")
        awaitRows(3, 2)
        val desk = app.store.backend.hosts.getValue("hansf-desktop")
        val lab = app.store.backend.hosts.getValue("hetzner-1")
        lab.setBlocking("c1", false)
        desk.setBlocking("c1", false)
        awaitRows(2, 1)
        Log.i("GoblinsGrouping", "before shrink")
        desk.setBlocking("c2", false)
        awaitRows(1, 1)
        val afterShrink = inspect("two lone waits", listOf("desk", "lab"))
        val approval = rows("desk").single().actions.single { it.title == "Approve" }.actionIntent
        desk.changeRequest("p3", "withdrawn")
        awaitRows(0, 1)
        approval.send()
        awaitRows(0, 1, 1)
        val afterWithdrawal = inspect("lone wait and stale note", listOf("lab", "stale"))
        lab.changeRequest("p2", "withdrawn")
        awaitRows(0, 0, 1)
        assertFalse(inspect("stale alone", listOf("stale")))
        val note = rows("stale").single()
        note.deleteIntent.send()
        awaitRows(0, 0)
        withTimeout(5000) {
            while (system.activeNotifications.any { it.notification.group == note.group }) delay(100)
        }
        assertEquals(0, desk.decisions)
        assertFalse("Aggregate after shrink=$afterShrink, after withdrawal=$afterWithdrawal",
            afterShrink || afterWithdrawal)
    }
}
