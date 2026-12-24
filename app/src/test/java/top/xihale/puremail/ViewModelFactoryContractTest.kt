package top.xihale.puremail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import top.xihale.puremail.core.FakeMailCoreGateway
import top.xihale.puremail.data.InMemorySecretStore
import top.xihale.puremail.data.InMemorySettingsRepository
import top.xihale.puremail.data.MailRepository
import top.xihale.puremail.data.UndoManager
import top.xihale.puremail.feature.accounts.AddAccountViewModel
import top.xihale.puremail.feature.inbox.MailboxViewModel
import top.xihale.puremail.feature.inbox.MainDispatcherRule
import top.xihale.puremail.feature.outbox.OutboxViewModel
import top.xihale.puremail.feature.search.SearchViewModel
import top.xihale.puremail.feature.settings.SettingsViewModel
import top.xihale.puremail.feature.thread.ThreadViewModel
import top.xihale.puremail.navigation.PureMailNavViewModel
import top.xihale.puremail.navigation.Route

@OptIn(ExperimentalCoroutinesApi::class)
class ViewModelFactoryContractTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private class UnrelatedViewModel : ViewModel()

    @Test
    fun `all refactored production factories reject unrelated ViewModel classes with IllegalArgumentException`() =
        runTest(mainDispatcherRule.dispatcher) {
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = FakeMailCoreGateway(seedSampleData = false),
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = mainDispatcherRule.dispatcher,
                )

            val factories =
                listOf(
                    PureMailNavViewModel.factory { Route.Mailbox },
                    AddAccountViewModel.factory(mailRepository = repo),
                    SettingsViewModel.factory(mailRepository = repo, settingsRepository = settings),
                    MailboxViewModel.factory(mailRepository = repo, settingsRepository = settings),
                    ThreadViewModel.factory(
                        mailRepository = repo,
                        settingsRepository = settings,
                        threadId = "thr-1",
                        mailboxId = "mb-1",
                    ),
                    SearchViewModel.factory(mailRepository = repo, settingsRepository = settings),
                    OutboxViewModel.factory(mailRepository = repo, settingsRepository = settings),
                )

            for (factory in factories) {
                assertThrows(IllegalArgumentException::class.java) {
                    ViewModelProvider(ViewModelStore(), factory)[UnrelatedViewModel::class.java]
                }
            }
        }

    @Test
    fun `non-SavedStateHandle production factories create their expected ViewModel types`() =
        runTest(mainDispatcherRule.dispatcher) {
            val settings = InMemorySettingsRepository()
            val repo =
                MailRepository(
                    gateway = FakeMailCoreGateway(seedSampleData = false),
                    secretStore = InMemorySecretStore(),
                    settingsRepository = settings,
                    undoManager = UndoManager(scope = backgroundScope),
                    scope = backgroundScope,
                    ioDispatcher = mainDispatcherRule.dispatcher,
                )

            val addAccountStore = ViewModelStore()
            val settingsStore = ViewModelStore()
            val mailboxStore = ViewModelStore()
            val threadStore = ViewModelStore()
            val searchStore = ViewModelStore()
            val outboxStore = ViewModelStore()
            try {
                assertEquals(
                    AddAccountViewModel::class.java,
                    ViewModelProvider(
                        addAccountStore,
                        AddAccountViewModel.factory(mailRepository = repo),
                    )[AddAccountViewModel::class.java]::class.java,
                )
                assertEquals(
                    SettingsViewModel::class.java,
                    ViewModelProvider(
                        settingsStore,
                        SettingsViewModel.factory(mailRepository = repo, settingsRepository = settings),
                    )[SettingsViewModel::class.java]::class.java,
                )
                assertEquals(
                    MailboxViewModel::class.java,
                    ViewModelProvider(
                        mailboxStore,
                        MailboxViewModel.factory(mailRepository = repo, settingsRepository = settings),
                    )[MailboxViewModel::class.java]::class.java,
                )
                assertEquals(
                    ThreadViewModel::class.java,
                    ViewModelProvider(
                        threadStore,
                        ThreadViewModel.factory(
                            mailRepository = repo,
                            settingsRepository = settings,
                            threadId = "thr-1",
                            mailboxId = "mb-1",
                        ),
                    )[ThreadViewModel::class.java]::class.java,
                )
                assertEquals(
                    SearchViewModel::class.java,
                    ViewModelProvider(
                        searchStore,
                        SearchViewModel.factory(mailRepository = repo, settingsRepository = settings),
                    )[SearchViewModel::class.java]::class.java,
                )
                assertEquals(
                    OutboxViewModel::class.java,
                    ViewModelProvider(
                        outboxStore,
                        OutboxViewModel.factory(mailRepository = repo, settingsRepository = settings),
                    )[OutboxViewModel::class.java]::class.java,
                )
            } finally {
                addAccountStore.clear()
                settingsStore.clear()
                mailboxStore.clear()
                threadStore.clear()
                searchStore.clear()
                outboxStore.clear()
            }
        }
}
