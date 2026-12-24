package top.xihale.puremail.feature.compose

import app.cash.turbine.test
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import top.xihale.puremail.R
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.OutboxStatus
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.feature.inbox.MainDispatcherRule
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
class ScheduleSendTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun presetsAreDistinctFutureAndRespectTimeFormat() {
        val zone = ZoneId.of("America/Los_Angeles")
        // Thursday Dec 24, 2026 06:41 PST
        val thursday = ZonedDateTime.of(2026, 12, 24, 6, 41, 0, 0, zone)

        val presets12 =
            buildScheduleSendPresets(
                now = thursday,
                timeFormat = TimeFormatPreference.H12,
                is24HourSystem = false,
                locale = Locale.US,
            )
        assertEquals(3, presets12.size)
        assertEquals(R.string.schedule_send_tomorrow_morning, presets12[0].titleRes)
        assertEquals("Dec 25, 8:00 AM", presets12[0].formattedTime)
        assertEquals(R.string.schedule_send_tomorrow_afternoon, presets12[1].titleRes)
        assertEquals("Dec 25, 1:00 PM", presets12[1].formattedTime)
        assertEquals(R.string.schedule_send_monday_morning, presets12[2].titleRes)
        assertEquals("Dec 28, 8:00 AM", presets12[2].formattedTime)

        val presets24 =
            buildScheduleSendPresets(
                now = thursday,
                timeFormat = TimeFormatPreference.H24,
                is24HourSystem = false,
                locale = Locale.US,
            )
        assertEquals("Dec 25, 08:00", presets24[0].formattedTime)
        assertEquals("Dec 25, 13:00", presets24[1].formattedTime)
        assertEquals("Dec 28, 08:00", presets24[2].formattedTime)

        // Sunday edge case: tomorrow is Monday, so preset 3 advances to the following Monday
        val sunday = ZonedDateTime.of(2026, 12, 27, 10, 0, 0, 0, zone)
        val sundayPresets =
            buildScheduleSendPresets(
                now = sunday,
                timeFormat = TimeFormatPreference.H12,
                is24HourSystem = false,
                locale = Locale.US,
            )
        assertEquals(3, sundayPresets.map { it.targetEpochMillis }.toSet().size)
        val mondayDate = Instant.ofEpochMilli(sundayPresets[2].targetEpochMillis).atZone(zone).toLocalDate()
        assertEquals(DayOfWeek.MONDAY, mondayDate.dayOfWeek)
        assertTrue(sundayPresets[2].targetEpochMillis > sundayPresets[1].targetEpochMillis)
    }

    @Test
    fun validateFutureScheduleTimeRejectsPastAndAcceptsFuture() {
        val zone = ZoneId.of("UTC")
        val now = ZonedDateTime.of(2026, 12, 24, 12, 0, 0, 0, zone).toInstant().toEpochMilli()

        assertNull(
            validateFutureScheduleTime(
                date = LocalDate.of(2026, 12, 24),
                hour = 11,
                minute = 59,
                zone = zone,
                nowMillis = now,
            ),
        )
        assertNull(
            validateFutureScheduleTime(
                date = LocalDate.of(2026, 12, 24),
                hour = 12,
                minute = 0,
                zone = zone,
                nowMillis = now,
            ),
        )
        val valid =
            validateFutureScheduleTime(
                date = LocalDate.of(2026, 12, 24),
                hour = 12,
                minute = 1,
                zone = zone,
                nowMillis = now,
            )
        assertNotNull(valid)
        assertTrue(valid!! > now)
    }

    @Test
    fun composeViewModelScheduleSendQueuesOutboxAndEmitsEvent() =
        runTest(mainDispatcherRule.dispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val alarmUpdates = mutableListOf<Long?>()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = mainDispatcherRule.dispatcher,
                    onScheduledSendChanged = { alarmUpdates += it },
                )
            repo.boot()
            val accountId =
                repo.accounts.value
                    .first()
                    .id

            val vm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.NEW,
                            accountId = accountId,
                            prefillTo = listOf("maya@studio.co"),
                            prefillSubject = "Q1 roadmap review",
                            prefillBody = "Hi Maya, let's review tomorrow.",
                        ),
                    savedStateHandle = androidx.lifecycle.SavedStateHandle(),
                    attachmentCacheDir = null,
                    operationScope = backgroundScope,
                )
            advanceUntilIdle()

            // Past timestamp rejected before submitting
            vm.scheduleSend(System.currentTimeMillis() - 60_000L)
            advanceUntilIdle()
            assertEquals(R.string.schedule_send_error_past_time, vm.uiState.value.errorResId)
            assertEquals(ComposeStatus.Editing, vm.uiState.value.status)

            val targetTime = System.currentTimeMillis() + 3_600_000L
            repo.scheduledSendEvents.test {
                vm.scheduleSend(targetTime)
                advanceUntilIdle()

                val event = awaitItem()
                assertEquals(targetTime, event.scheduledAtMillis)
                assertEquals(ComposeStatus.Queued, vm.uiState.value.status)
                assertEquals(1, repo.outboxMessages.value.size)
                assertEquals(OutboxStatus.SCHEDULED, repo.outboxMessages.value[0].status)
                assertEquals(targetTime, repo.outboxMessages.value[0].scheduledAt)
                assertEquals(targetTime, alarmUpdates.lastOrNull())

                cancelAndIgnoreRemainingEvents()
            }
        }
}
