package top.xihale.puremail.feature.compose

import app.cash.turbine.test
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import top.xihale.puremail.R
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.core.OutboxStatus
import top.xihale.puremail.core.OutgoingAttachment
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.TimeFormatPreference
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.feature.inbox.MainDispatcherRule
import top.xihale.puremail.ui.components.resolveFutureDateTimeMillis
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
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
    fun resolveFutureDateTimeMillisRejectsPastAndAcceptsFuture() {
        val zone = ZoneId.of("UTC")
        val now = ZonedDateTime.of(2026, 12, 24, 12, 0, 0, 0, zone).toInstant().toEpochMilli()

        assertNull(
            resolveFutureDateTimeMillis(
                date = LocalDate.of(2026, 12, 24),
                hour = 11,
                minute = 59,
                zone = zone,
                nowMillis = now,
            ),
        )
        assertNull(
            resolveFutureDateTimeMillis(
                date = LocalDate.of(2026, 12, 24),
                hour = 12,
                minute = 0,
                zone = zone,
                nowMillis = now,
            ),
        )
        val valid =
            resolveFutureDateTimeMillis(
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

    @Test
    fun resolveDefaultScheduleDateTimeRoundsTodayToNext15MinSlotAtLeast15MinAhead() {
        val zone = ZoneId.of("America/Los_Angeles")
        val today = LocalDate.of(2026, 12, 25)

        // 2:10 PM -> +15m = 2:25 PM -> next 15-min slot is 2:30 PM
        val at210 =
            resolveDefaultScheduleDateTime(
                pickedDate = today,
                now = ZonedDateTime.of(today, LocalTime.of(14, 10, 0), zone),
            )
        assertEquals(today, at210.toLocalDate())
        assertEquals(LocalTime.of(14, 30), at210.toLocalTime())

        // Exact boundary 2:00:00 PM -> 2:15 PM
        val at200 =
            resolveDefaultScheduleDateTime(
                pickedDate = today,
                now = ZonedDateTime.of(today, LocalTime.of(14, 0, 0), zone),
            )
        assertEquals(today, at200.toLocalDate())
        assertEquals(LocalTime.of(14, 15), at200.toLocalTime())

        // 1 second past boundary 2:00:01 PM -> 2:15 is < 15 min ahead, so rounds to 2:30 PM
        val at20001 =
            resolveDefaultScheduleDateTime(
                pickedDate = today,
                now = ZonedDateTime.of(today, LocalTime.of(14, 0, 1), zone),
            )
        assertEquals(today, at20001.toLocalDate())
        assertEquals(LocalTime.of(14, 30), at20001.toLocalTime())

        // Last slot today: 11:30:00 PM -> 11:45 PM
        val at2330 =
            resolveDefaultScheduleDateTime(
                pickedDate = today,
                now = ZonedDateTime.of(today, LocalTime.of(23, 30, 0), zone),
            )
        assertEquals(today, at2330.toLocalDate())
        assertEquals(LocalTime.of(23, 45), at2330.toLocalTime())
    }

    @Test
    fun resolveDefaultScheduleDateTimeRollsToTomorrowMorningWhenNoSlotRemainsToday() {
        val zone = ZoneId.of("America/Los_Angeles")
        val today = LocalDate.of(2026, 12, 25)
        val tomorrow = today.plusDays(1)

        // 11:30:01 PM -> +15m = 11:45:01 PM -> next slot is 00:00 tomorrow -> roll to tomorrow 08:00
        val at233001 =
            resolveDefaultScheduleDateTime(
                pickedDate = today,
                now = ZonedDateTime.of(today, LocalTime.of(23, 30, 1), zone),
            )
        assertEquals(tomorrow, at233001.toLocalDate())
        assertEquals(LocalTime.of(8, 0), at233001.toLocalTime())

        // 11:50 PM -> rolls to tomorrow 08:00
        val at2350 =
            resolveDefaultScheduleDateTime(
                pickedDate = today,
                now = ZonedDateTime.of(today, LocalTime.of(23, 50, 0), zone),
            )
        assertEquals(tomorrow, at2350.toLocalDate())
        assertEquals(LocalTime.of(8, 0), at2350.toLocalTime())
    }

    @Test
    fun resolveDefaultScheduleDateTimePreservesRescheduleInitialTimeWhenFuture() {
        val zone = ZoneId.of("America/Los_Angeles")
        val today = LocalDate.of(2026, 12, 25)
        val tomorrow = today.plusDays(1)
        val now = ZonedDateTime.of(today, LocalTime.of(14, 10, 0), zone)

        // Rescheduling a future time later today preserves that time
        val futureToday = ZonedDateTime.of(today, LocalTime.of(16, 45, 0), zone)
        val preservedToday =
            resolveDefaultScheduleDateTime(
                pickedDate = today,
                now = now,
                initialScheduledAt = futureToday,
            )
        assertEquals(today, preservedToday.toLocalDate())
        assertEquals(LocalTime.of(16, 45), preservedToday.toLocalTime())

        // Rescheduling an overdue time today computes next future 15-min slot instead of past time
        val pastToday = ZonedDateTime.of(today, LocalTime.of(10, 0, 0), zone)
        val adjustedToday =
            resolveDefaultScheduleDateTime(
                pickedDate = today,
                now = now,
                initialScheduledAt = pastToday,
            )
        assertEquals(today, adjustedToday.toLocalDate())
        assertEquals(LocalTime.of(14, 30), adjustedToday.toLocalTime())

        // Picking a future date with no explicit initial time defaults to 08:00
        val defaultTomorrow =
            resolveDefaultScheduleDateTime(
                pickedDate = tomorrow,
                now = now,
                initialScheduledAt = null,
            )
        assertEquals(tomorrow, defaultTomorrow.toLocalDate())
        assertEquals(LocalTime.of(8, 0), defaultTomorrow.toLocalTime())

        // Picking a future date with an explicit reschedule time preserves its local time
        val rescheduledTomorrow =
            resolveDefaultScheduleDateTime(
                pickedDate = tomorrow,
                now = now,
                initialScheduledAt = futureToday,
            )
        assertEquals(tomorrow, rescheduledTomorrow.toLocalDate())
        assertEquals(LocalTime.of(16, 45), rescheduledTomorrow.toLocalTime())
    }

    @Test
    fun prepareScheduleSendValidatesRecipientsPendingInputAndAttachmentsBeforeOpeningSheet() =
        runTest(mainDispatcherRule.dispatcher) {
            val gateway = FakeMailCoreGateway(seedSampleData = true)
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = gateway,
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = mainDispatcherRule.dispatcher,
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
                        ),
                    savedStateHandle = androidx.lifecycle.SavedStateHandle(),
                    attachmentCacheDir = null,
                    operationScope = backgroundScope,
                )
            advanceUntilIdle()

            // 1. Missing recipients blocks opening the sheet and sets inline error
            assertFalse(vm.prepareScheduleSend())
            assertEquals(R.string.compose_error_no_recipient, vm.uiState.value.errorResId)

            // 2. Invalid pending recipient input blocks opening the sheet
            vm.updateRecipientInput(RecipientField.TO, "not-an-email")
            assertFalse(vm.prepareScheduleSend())
            assertNotNull(vm.uiState.value.errorResId)

            // 3. Valid pending recipient input is committed and passes validation
            vm.updateRecipientInput(RecipientField.TO, "maya@studio.co")
            assertTrue(vm.prepareScheduleSend())
            assertNull(vm.uiState.value.errorResId)
            assertEquals(
                listOf("maya@studio.co"),
                vm.uiState.value.to
                    .map { it.email },
            )

            // 4. Oversized attachments (> 25 MB) block opening the sheet with error_attachments_too_large
            val tempFile =
                java.io.File
                    .createTempFile("oversized", ".bin")
                    .apply { deleteOnExit() }
            java.io.RandomAccessFile(tempFile, "rw").use { it.setLength(MAX_COMPOSE_ATTACHMENT_BYTES + 1L) }
            val oversizedVm =
                ComposeViewModel(
                    mailRepository = repo,
                    settingsRepository = settings,
                    initialParams =
                        ComposeInitialParams(
                            mode = ComposeMode.NEW,
                            accountId = accountId,
                            prefillTo = listOf("maya@studio.co"),
                            sharedAttachments =
                                listOf(
                                    OutgoingAttachment(tempFile.absolutePath, "huge.bin", "application/octet-stream"),
                                ),
                        ),
                    savedStateHandle = androidx.lifecycle.SavedStateHandle(),
                    attachmentCacheDir = null,
                    operationScope = backgroundScope,
                )
            advanceUntilIdle()
            assertFalse(oversizedVm.prepareScheduleSend())
            assertEquals(R.string.error_attachments_too_large, oversizedVm.uiState.value.errorResId)
        }
}
