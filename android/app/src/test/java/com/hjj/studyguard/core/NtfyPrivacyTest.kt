package com.hjj.studyguard.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NtfyPrivacyTest {
    @Test
    fun freshSettingsAreDisabled() {
        val settings = GuardSettings()
        assertFalse(settings.ntfyEnabled)
        assertTrue(settings.ntfyTopic.isEmpty())
        assertFalse(GuardSettings.canReportNtfy(settings.ntfyEnabled, settings.ntfyTopic))
    }

    @Test
    fun requiresEnabledAndValidCustomTopic() {
        val invalid = listOf("", " ", GuardSettings.DEFAULT_NTFY_TOPIC,
            GuardSettings.DEFAULT_NTFY_TOPIC.lowercase(), "some/path", "x".repeat(65))
        invalid.forEach { topic ->
            assertFalse(GuardSettings.canReportNtfy(true, topic))
        }
        assertFalse(GuardSettings.canReportNtfy(false, "studyguard-test-123"))
        assertTrue(GuardSettings.canReportNtfy(true, "studyguard-test-123"))
        assertTrue(GuardSettings.canReportNtfy(true, " studyguard_test-123 "))
    }

    @Test
    fun rejectedReportsNeverScheduleNetworkWork() {
        // Rejection is synchronous and occurs before executor.execute.
        val blocked = listOf(false to "studyguard-test-123", true to "", true to " ",
            true to GuardSettings.DEFAULT_NTFY_TOPIC, true to "some/path")
        blocked.forEach { (enabled, topic) ->
            var result: Boolean? = null
            NtfyReporter.reportAsync(enabled, topic, "TEST", "not sent") { ok, _ -> result = ok }
            assertTrue(result == false)
        }
    }
}
