use std::collections::{BTreeMap, HashMap, HashSet, VecDeque};
use std::path::PathBuf;
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::{Arc, RwLock};
use std::time::{Duration, Instant};

use mail_model::{
    Account, Attachment, Authentication, CoreEvent, Credential, Error, FetchedMessage, Mailbox,
    MailboxRole, ParsedSearchQuery, RemoteMailbox, RenderedBody, Result, SyncErrorKind, SyncStatus,
    normalize_stream_scope_value, now_millis,
};
use mail_store::{MailboxSyncState, Store};
use proto_imap::{
    BodyPart, FetchedSummary, FlagUpdate, ImapConnection, MailboxStatus, encode_utf7_imap, uid_set,
    validate_folder_leaf_name,
};
use tokio::sync::{Semaphore, mpsc, oneshot};

use crate::credentials::{self, TokenCache};
use crate::events::Events;
use crate::operations::{self, MAX_ATTEMPTS, Operation, Source};
use crate::{run_bg_blocking, run_bg_blocking_opt, run_blocking};

const FETCH_BATCH_SIZE: usize = 50;
const UID_CHECK_BATCH_SIZE: usize = 500;
const RECLASSIFY_BATCHES: usize = 20;
const CONNECTION_IDLE_TIMEOUT: Duration = Duration::from_secs(5 * 60);
const BODY_FETCH_TIMEOUT: Duration = Duration::from_secs(12);
const SELECTIVE_BODY_FETCH_THRESHOLD_BYTES: u64 = 128 * 1024;
const BODY_FAST_RETRY_WINDOW: Duration = Duration::from_secs(4);
const CONNECTION_CHECK_AFTER_MS: i64 = 30 * 1000;
const MAILBOX_LIST_MAX_AGE: Duration = Duration::from_secs(15 * 60);
const FLAG_RESYNC_INTERVAL_MS: i64 = 5 * 60 * 1000;
const OLDER_UID_RECONCILE_INTERVAL_MS: i64 = 6 * 60 * 60 * 1000;
const ONE_DAY_MS: i64 = 24 * 60 * 60 * 1000;
const MAX_ACTIVE_MAILBOXES: usize = 5;
const MAX_CACHED_BODYSTRUCTURES: usize = 32;

pub enum Command {
    Sync {
        mailbox_ids: Option<Vec<i64>>,
        force: bool,
    },
    LoadOlder {
        mailbox_id: i64,
    },
    FetchBody {
        email_id: i64,
        reply: oneshot::Sender<Result<RenderedBody>>,
    },
    SaveAttachment {
        email_id: i64,
        index: u32,
        directory: PathBuf,
        reply: oneshot::Sender<Result<String>>,
    },
    SaveAttachments {
        email_id: i64,
        indices: Vec<u32>,
        directory: PathBuf,
        skip_cache_check: bool,
        reply: oneshot::Sender<Result<Vec<Result<String>>>>,
    },
    SaveSource {
        email_id: i64,
        directory: PathBuf,
        reply: oneshot::Sender<Result<String>>,
    },
    DrainOperations,
    DrainOperationsSync {
        reply: oneshot::Sender<()>,
    },
    Disconnect,
    SyncInboxes {
        reply: oneshot::Sender<()>,
    },
    SearchRemote {
        query: String,
        mailbox_ids: Vec<i64>,
        max_total: usize,
        reply: oneshot::Sender<Result<u32>>,
    },
    CreateMailbox {
        name: String,
        parent_mailbox_id: Option<i64>,
        reply: oneshot::Sender<Result<Mailbox>>,
    },
    RenameMailbox {
        mailbox_id: i64,
        new_name: String,
        reply: oneshot::Sender<Result<Mailbox>>,
    },
    DeleteMailbox {
        mailbox_id: i64,
        reply: oneshot::Sender<Result<()>>,
    },
}

pub type Secret = Arc<RwLock<Option<String>>>;

pub type Heartbeat = Arc<AtomicI64>;

pub struct Worker {
    pub account: Account,
    pub secret: Secret,
    pub smtp_secret: Secret,
    pub tokens: TokenCache,
    pub store: Arc<Store>,
    pub events: Events,
    pub receiver: mpsc::UnboundedReceiver<Command>,
    pub heartbeat: Heartbeat,
    bg_blocking: Arc<Semaphore>,
    deferred: VecDeque<Command>,
    connection: Option<ImapConnection>,
    connection_used_at: i64,
    active_mailboxes: VecDeque<i64>,
    bodystructure_cache: VecDeque<((String, u32), Vec<BodyPart>)>,
    mailbox_list_refreshed_at: Option<Instant>,
    older_uid_checked_at: HashMap<i64, i64>,
    failed: bool,
    synced_at: Option<i64>,
    pending_draft_message_ids: Vec<String>,
}

impl Worker {
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        account: Account,
        secret: Secret,
        smtp_secret: Secret,
        tokens: TokenCache,
        store: Arc<Store>,
        events: Events,
        receiver: mpsc::UnboundedReceiver<Command>,
        bg_blocking: Arc<Semaphore>,
    ) -> Worker {
        Worker {
            account,
            secret,
            smtp_secret,
            tokens,
            store,
            events,
            receiver,
            heartbeat: Heartbeat::default(),
            bg_blocking,
            deferred: VecDeque::new(),
            connection: None,
            connection_used_at: 0,
            active_mailboxes: VecDeque::new(),
            bodystructure_cache: VecDeque::new(),
            mailbox_list_refreshed_at: None,
            older_uid_checked_at: HashMap::new(),
            failed: false,
            synced_at: None,
            pending_draft_message_ids: Vec::new(),
        }
    }

    pub async fn run(mut self) {
        loop {
            self.serve_urgent().await;
            let command = match self.deferred.pop_front() {
                Some(command) => command,
                None => {
                    let retry_delay = self.next_retry_delay().await;
                    tokio::select! {
                        command = self.receiver.recv() => match command {
                            Some(command) => command,
                            None => break,
                        },
                        _ = tokio::time::sleep(retry_delay.unwrap_or_default()), if retry_delay.is_some() => Command::DrainOperations,
                        _ = tokio::time::sleep(CONNECTION_IDLE_TIMEOUT), if self.connection.is_some() => Command::Disconnect,
                    }
                }
            };
            self.beat();
            self.handle(command).await;
            self.heartbeat.store(0, Ordering::SeqCst);
        }
        self.disconnect().await;
    }

    fn beat(&self) {
        self.heartbeat.store(now_millis(), Ordering::SeqCst);
    }

    async fn handle(&mut self, command: Command) {
        match command {
            Command::Sync { mailbox_ids, force } => {
                let mut targets = mailbox_ids;
                let mut force = force;
                while let Some(position) = self
                    .deferred
                    .iter()
                    .position(|queued| matches!(queued, Command::Sync { .. }))
                {
                    if let Some(Command::Sync {
                        mailbox_ids: queued_ids,
                        force: queued_force,
                    }) = self.deferred.remove(position)
                    {
                        force |= queued_force;
                        targets = match (targets, queued_ids) {
                            (Some(mut ids), Some(queued_ids)) => {
                                ids.extend(queued_ids);
                                Some(ids)
                            }
                            _ => None,
                        };
                    }
                }
                self.sync(targets, force).await;
            }
            Command::LoadOlder { mailbox_id } => {
                let store = self.store.clone();
                let account_id = self.account.id.clone();
                let prepared = run_bg_blocking(&self.bg_blocking, move || {
                    let previous = store.mailbox_sync_state(mailbox_id)?;
                    let already_exhausted = previous.synced_at.is_some()
                        && match (store.mailbox(mailbox_id), store.local_uid_count(mailbox_id)) {
                            (Ok(mailbox), Ok(local_count)) => local_count >= mailbox.total_count,
                            _ => false,
                        };
                    if already_exhausted {
                        return Ok(None);
                    }
                    let sync_window_days = store
                        .account_sync_window_days(&account_id)
                        .unwrap_or(mail_model::DEFAULT_SYNC_WINDOW_DAYS);
                    let mut next = previous.clone();
                    if sync_window_days == 0 {
                        next.sync_since = None;
                    } else {
                        let window_ms = i64::from(sync_window_days) * ONE_DAY_MS;
                        let start = next.sync_since.unwrap_or_else(|| now_millis() - window_ms);
                        next.sync_since = Some(start - window_ms);
                    }
                    next.synced_at = None;
                    store.save_mailbox_sync_state(mailbox_id, &next)?;
                    Ok(Some(previous))
                })
                .await;
                if let Ok(Some(previous)) = prepared {
                    self.sync(Some(vec![mailbox_id]), true).await;
                    if self.failed {
                        let store = self.store.clone();
                        let _ = run_bg_blocking(&self.bg_blocking, move || {
                            store.save_mailbox_sync_state(mailbox_id, &previous)
                        })
                        .await;
                    }
                }
            }
            Command::DrainOperations => match self.drain_operations().await {
                Ok(refresh) if !refresh.is_empty() => self.sync(Some(refresh), false).await,
                Ok(_) => {}
                Err(error) => self.report(error),
            },
            Command::DrainOperationsSync { reply } => {
                match self.drain_operations().await {
                    Ok(refresh) if !refresh.is_empty() => self.sync(Some(refresh), false).await,
                    Ok(_) => {}
                    Err(error) => self.report(error),
                }
                let _ = reply.send(());
            }
            Command::Disconnect => self.disconnect().await,
            Command::SyncInboxes { reply } => {
                let store = self.store.clone();
                let account_id = self.account.id.clone();
                let targets = run_bg_blocking(&self.bg_blocking, move || {
                    store.background_sync_mailbox_ids(&account_id)
                })
                .await
                .ok()
                .filter(|ids| !ids.is_empty());
                self.sync(targets, false).await;
                let _ = reply.send(());
            }
            urgent => self.handle_urgent(urgent).await,
        }
    }

    async fn run_urgent<T>(
        &mut self,
        reply: oneshot::Sender<Result<T>>,
        retry_window: Option<Duration>,
        mut action: impl AsyncFnMut(&mut Self, &oneshot::Sender<Result<T>>) -> Result<T>,
    ) {
        if reply.is_closed() {
            return;
        }
        let reused = self.connection.is_some();
        let started = retry_window.map(|_| Instant::now());
        let mut result = action(self, &reply).await;
        if reused
            && !reply.is_closed()
            && retry_on_new_connection(&result)
            && retry_window
                .zip(started)
                .is_none_or(|(window, started)| started.elapsed() < window)
        {
            self.connection = None;
            result = action(self, &reply).await;
        }
        if let Err(error) = &result {
            self.forget_connection_on(error);
        }
        let _ = reply.send(result);
    }

    async fn handle_interactive_read(&mut self, command: Command) {
        match command {
            Command::FetchBody { email_id, reply } => {
                self.run_urgent(
                    reply,
                    Some(BODY_FAST_RETRY_WINDOW),
                    async move |worker: &mut Self, _| worker.fetch_body(email_id).await,
                )
                .await;
            }
            Command::SaveAttachment {
                email_id,
                index,
                directory,
                reply,
            } => {
                self.run_urgent(reply, None, async move |worker: &mut Self, _| {
                    worker
                        .save_attachment(email_id, index, directory.clone())
                        .await
                })
                .await;
            }
            Command::SaveAttachments {
                email_id,
                indices,
                directory,
                skip_cache_check,
                reply,
            } => {
                self.run_urgent(reply, None, async move |worker: &mut Self, _| {
                    worker
                        .save_attachments(email_id, &indices, directory.clone(), skip_cache_check)
                        .await
                })
                .await;
            }
            Command::SaveSource {
                email_id,
                directory,
                reply,
            } => {
                self.run_urgent(reply, None, async move |worker: &mut Self, _| {
                    worker.save_source(email_id, directory.clone()).await
                })
                .await;
            }
            other => self.deferred.push_back(other),
        }
    }

    async fn handle_urgent(&mut self, command: Command) {
        match command {
            command @ (Command::FetchBody { .. }
            | Command::SaveAttachment { .. }
            | Command::SaveAttachments { .. }
            | Command::SaveSource { .. }) => self.handle_interactive_read(command).await,
            Command::SearchRemote {
                query,
                mailbox_ids,
                max_total,
                reply,
            } => {
                self.run_urgent(
                    reply,
                    None,
                    async move |worker: &mut Self, reply: &oneshot::Sender<Result<u32>>| {
                        worker
                            .search_remote(&query, &mailbox_ids, max_total, || reply.is_closed())
                            .await
                    },
                )
                .await;
            }
            Command::CreateMailbox {
                name,
                parent_mailbox_id,
                reply,
            } => {
                self.run_urgent(reply, None, async move |worker: &mut Self, _| {
                    worker.create_mailbox(&name, parent_mailbox_id).await
                })
                .await;
            }
            Command::RenameMailbox {
                mailbox_id,
                new_name,
                reply,
            } => {
                self.run_urgent(reply, None, async move |worker: &mut Self, _| {
                    worker.rename_mailbox(mailbox_id, &new_name).await
                })
                .await;
            }
            Command::DeleteMailbox { mailbox_id, reply } => {
                self.run_urgent(reply, None, async move |worker: &mut Self, _| {
                    worker.delete_mailbox(mailbox_id).await
                })
                .await;
            }
            other => self.deferred.push_back(other),
        }
    }

    async fn serve_urgent_commands(&mut self, mut handle: impl AsyncFnMut(&mut Self, Command)) {
        while let Ok(command) = self.receiver.try_recv() {
            match command {
                Command::DrainOperations => match self.drain_operations().await {
                    Ok(refresh) if !refresh.is_empty() => {
                        self.deferred.push_back(Command::Sync {
                            mailbox_ids: Some(refresh),
                            force: false,
                        });
                    }
                    Ok(_) => {}
                    Err(error) => self.report(error),
                },
                command => handle(self, command).await,
            }
        }
    }

    async fn serve_urgent(&mut self) {
        self.serve_urgent_commands(async |worker, command| worker.handle_urgent(command).await)
            .await;
    }

    async fn serve_urgent_non_search(&mut self) {
        self.serve_urgent_commands(async |worker, command| {
            worker.handle_interactive_read(command).await
        })
        .await;
    }

    async fn postpone_operation_and_notify(
        &self,
        pending_id: i64,
        attempts: u32,
        detail: String,
        is_send: bool,
    ) -> Result<()> {
        let retry_at = now_millis() + operations::backoff_ms(attempts);
        let store = self.store.clone();
        let failed_count = run_bg_blocking(&self.bg_blocking, move || {
            store.postpone_operation(pending_id, attempts, retry_at, &detail)?;
            Ok(if is_send {
                store.failed_send_count(None).unwrap_or(0)
            } else {
                0
            })
        })
        .await?;
        if is_send {
            crate::emit_outbox_changed(&self.events, Some(self.account.id.clone()), failed_count);
        }
        Ok(())
    }

    async fn next_retry_delay(&self) -> Option<Duration> {
        if !self.has_secret() {
            return None;
        }
        let store = self.store.clone();
        let account_id = self.account.id.clone();
        let retry_at = run_bg_blocking(&self.bg_blocking, move || {
            store.next_operation_retry_at(&account_id)
        })
        .await
        .ok()
        .flatten()?;
        Some(Duration::from_millis(
            retry_at.saturating_sub(now_millis()).max(0) as u64,
        ))
    }

    async fn credential(&self) -> Result<Credential> {
        credentials::credential(&self.account, &self.secret, &self.tokens, &self.events).await
    }

    fn has_secret(&self) -> bool {
        self.secret
            .read()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
            .is_some()
    }

    fn keep_connection(&mut self, connection: ImapConnection) {
        self.connection = Some(connection);
        self.connection_used_at = now_millis();
    }

    async fn take_connection(&mut self) -> Result<ImapConnection> {
        if let Some(mut connection) = self.connection.take() {
            let idle = now_millis() - self.connection_used_at > CONNECTION_CHECK_AFTER_MS;
            if !connection.is_poisoned() && (!idle || connection.noop().await.is_ok()) {
                return Ok(connection);
            }
        }
        let credential = self.credential().await?;
        proto_imap::connect(&self.account.imap, &self.account.username, &credential).await
    }

    fn forget_connection_on(&mut self, error: &Error) {
        if matches!(error, Error::Network(_) | Error::Auth) {
            self.connection = None;
        }
    }

    async fn disconnect(&mut self) {
        if let Some(connection) = self.connection.take() {
            connection.logout().await;
        }
    }

    fn set_status(&self, status: SyncStatus) {
        self.events.emit(CoreEvent::SyncState {
            account_id: self.account.id.clone(),
            status,
        });
    }

    fn report(&mut self, error: Error) {
        self.forget_connection_on(&error);
        let (kind, message) = match &error {
            Error::Auth => {
                self.events.emit(CoreEvent::AuthRequired {
                    account_id: self.account.id.clone(),
                });
                (SyncErrorKind::Auth, error.to_string())
            }
            Error::Network(message) => (SyncErrorKind::Network, message.clone()),
            other => (SyncErrorKind::Server, other.to_string()),
        };
        self.failed = true;
        self.set_status(SyncStatus::Failed { kind, message });
    }

    async fn sync(&mut self, mailbox_ids: Option<Vec<i64>>, force: bool) {
        if !self.has_secret() {
            return;
        }
        struct SyncStatusGuard {
            events: Events,
            account_id: String,
            last_synced_at: Option<i64>,
            finished: bool,
        }
        impl Drop for SyncStatusGuard {
            fn drop(&mut self) {
                if !self.finished {
                    self.events.emit(CoreEvent::SyncState {
                        account_id: std::mem::take(&mut self.account_id),
                        status: SyncStatus::Idle {
                            last_synced_at: self.last_synced_at,
                        },
                    });
                }
            }
        }
        self.set_status(SyncStatus::Syncing);
        let mut guard = SyncStatusGuard {
            events: self.events.clone(),
            account_id: self.account.id.clone(),
            last_synced_at: self.synced_at,
            finished: false,
        };
        let reused = self.connection.is_some();
        let mut result = self.sync_once(mailbox_ids.clone(), force).await;
        if reused && self.connection.is_none() && matches!(result, Err(Error::Network(_))) {
            result = self.sync_once(mailbox_ids.clone(), force).await;
        }
        guard.finished = true;
        match result {
            Ok(()) => {
                self.failed = false;
                self.synced_at = Some(now_millis());
                self.emit_pending_saved_drafts().await;
                self.set_status(SyncStatus::Idle {
                    last_synced_at: self.synced_at,
                });
            }
            Err(error) => self.report(error),
        }
    }

    async fn sync_once(&mut self, mailbox_ids: Option<Vec<i64>>, force: bool) -> Result<()> {
        self.drain_operations().await?;
        self.serve_urgent().await;
        let stale_list = self
            .mailbox_list_refreshed_at
            .is_none_or(|at| at.elapsed() > MAILBOX_LIST_MAX_AGE);
        if force || stale_list {
            self.refresh_mailbox_list().await?;
            self.serve_urgent().await;
        }
        let mut unfinished = Vec::new();
        let mut targets = self.targets(mailbox_ids).await?;
        if let Some(selected) = self
            .connection
            .as_ref()
            .and_then(ImapConnection::selected_mailbox)
        {
            defer_selected_target(&mut targets, selected);
        }
        for mailbox in &targets {
            self.serve_urgent().await;
            if let Some(pending) = self
                .sync_mailbox_step(mailbox, force, Some(FETCH_BATCH_SIZE))
                .await?
            {
                unfinished.push((mailbox, pending));
            }
        }
        for (mailbox, pending) in unfinished {
            self.serve_urgent().await;
            self.finish_mailbox_sync(mailbox, pending).await?;
        }
        for mailbox in &targets {
            if mailbox.role == Some(MailboxRole::Inbox) {
                self.reclassify_older_messages(mailbox).await?;
            }
        }
        self.drain_operations().await?;
        Ok(())
    }

    async fn refresh_mailbox_list(&mut self) -> Result<()> {
        let remote_mailboxes = self
            .with_imap(None, async |connection| connection.list_mailboxes().await)
            .await?;
        let store = self.store.clone();
        let account_id = self.account.id.clone();
        let changed = run_bg_blocking(&self.bg_blocking, move || {
            store.replace_mailboxes(&account_id, &remote_mailboxes)
        })
        .await?;
        self.mailbox_list_refreshed_at = Some(Instant::now());
        if changed {
            self.events.emit(CoreEvent::AccountsChanged);
        }
        Ok(())
    }

    async fn create_mailbox(
        &mut self,
        name: &str,
        parent_mailbox_id: Option<i64>,
    ) -> Result<Mailbox> {
        let trimmed = name.trim();
        validate_folder_leaf_name(trimmed, None)?;
        let parent = if let Some(parent_id) = parent_mailbox_id {
            let store = self.store.clone();
            let account_id = self.account.id.clone();
            let parent = run_blocking(move || store.mailbox(parent_id)).await?;
            if parent.account_id != account_id {
                return Err(Error::InvalidInput(
                    "parent folder belongs to a different account".into(),
                ));
            }
            Some(parent)
        } else {
            None
        };

        let encoded_leaf = encode_utf7_imap(trimmed);
        let parent_remote = parent.as_ref().map(|p| p.remote_name.clone());
        let trimmed_owned = trimmed.to_owned();
        let remote_name = self
            .with_imap(None, async |connection| {
                let delimiter = connection.hierarchy_delimiter().await?;
                validate_folder_leaf_name(&trimmed_owned, Some(&delimiter))?;
                let remote_name = match &parent_remote {
                    Some(prefix) => format!("{prefix}{delimiter}{encoded_leaf}"),
                    None => encoded_leaf,
                };
                connection.create_mailbox(&remote_name).await?;
                Ok(remote_name)
            })
            .await?;

        let depth = parent.as_ref().map_or(0, |p| p.depth.saturating_add(1));
        let remote = RemoteMailbox {
            remote_name,
            name: trimmed.to_owned(),
            depth,
            role: None,
            selectable: true,
        };
        let store = self.store.clone();
        let account_id = self.account.id.clone();
        let created = run_blocking(move || store.insert_mailbox(&account_id, &remote)).await?;
        self.events.emit(CoreEvent::AccountsChanged);
        self.events.mailboxes_changed([created.id]);
        Ok(created)
    }

    async fn load_custom_mailbox(
        &self,
        mailbox_id: i64,
        system_folder_error: &'static str,
    ) -> Result<Mailbox> {
        let store = self.store.clone();
        let account_id = self.account.id.clone();
        let existing = run_blocking(move || store.mailbox(mailbox_id)).await?;
        if existing.account_id != account_id {
            return Err(Error::InvalidInput(
                "folder belongs to a different account".into(),
            ));
        }
        if existing.role.is_some() {
            return Err(Error::InvalidInput(system_folder_error.into()));
        }
        Ok(existing)
    }

    async fn rename_mailbox(&mut self, mailbox_id: i64, new_name: &str) -> Result<Mailbox> {
        let trimmed = new_name.trim();
        validate_folder_leaf_name(trimmed, None)?;
        let existing = self
            .load_custom_mailbox(mailbox_id, "system folders cannot be renamed")
            .await?;

        let encoded_leaf = encode_utf7_imap(trimmed);
        let old_remote = existing.remote_name.clone();
        let trimmed_owned = trimmed.to_owned();
        let (new_remote_name, delimiter) = self
            .with_imap(None, async |connection| {
                let delimiter = connection.hierarchy_delimiter().await?;
                validate_folder_leaf_name(&trimmed_owned, Some(&delimiter))?;
                let new_remote_name = match old_remote.rsplit_once(&delimiter) {
                    Some((prefix, _)) => format!("{prefix}{delimiter}{encoded_leaf}"),
                    None => encoded_leaf,
                };
                if new_remote_name != old_remote {
                    connection
                        .rename_mailbox(&old_remote, &new_remote_name)
                        .await?;
                }
                Ok((new_remote_name, delimiter))
            })
            .await?;

        let store = self.store.clone();
        let new_name_owned = trimmed.to_owned();
        let depth = existing.depth;
        let updated = run_blocking(move || {
            store.rename_mailbox(
                mailbox_id,
                &new_remote_name,
                &new_name_owned,
                depth,
                &delimiter,
            )
        })
        .await?;
        self.events.emit(CoreEvent::AccountsChanged);
        self.events.mailboxes_changed([updated.id]);
        Ok(updated)
    }

    async fn delete_mailbox(&mut self, mailbox_id: i64) -> Result<()> {
        let existing = self
            .load_custom_mailbox(mailbox_id, "system folders cannot be deleted")
            .await?;

        let remote_name = existing.remote_name.clone();
        self.with_imap(None, async |connection| {
            connection.delete_mailbox(&remote_name).await
        })
        .await?;

        let store = self.store.clone();
        let deleted_ids = run_blocking(move || store.delete_mailbox(mailbox_id)).await?;
        self.active_mailboxes.retain(|id| !deleted_ids.contains(id));
        self.events.emit(CoreEvent::AccountsChanged);
        self.events.mailboxes_changed(deleted_ids);
        Ok(())
    }

    async fn targets(&mut self, mailbox_ids: Option<Vec<i64>>) -> Result<Vec<Mailbox>> {
        let store = self.store.clone();
        let account_id = self.account.id.clone();
        let mailboxes = run_bg_blocking(&self.bg_blocking, move || {
            store.list_mailboxes(Some(&account_id))
        })
        .await?;
        if let Some(ids) = mailbox_ids {
            for id in &ids {
                self.active_mailboxes.retain(|active| active != id);
                self.active_mailboxes.push_front(*id);
            }
            self.active_mailboxes.truncate(MAX_ACTIVE_MAILBOXES);
            return Ok(mailboxes
                .into_iter()
                .filter(|mailbox| ids.contains(&mailbox.id) && mailbox.selectable)
                .collect());
        }
        Ok(mailboxes
            .into_iter()
            .filter(|mailbox| mailbox.selectable)
            .filter(|mailbox| {
                mailbox
                    .role
                    .is_some_and(MailboxRole::is_synced_in_background)
                    || mailbox.sync_in_background
                    || self.active_mailboxes.contains(&mailbox.id)
            })
            .collect())
    }

    async fn with_imap<T>(
        &mut self,
        remote_name: Option<&str>,
        action: impl AsyncFnOnce(&mut ImapConnection) -> Result<T>,
    ) -> Result<T> {
        let mut connection = self.take_connection().await?;
        let result = async {
            if let Some(remote_name) = remote_name {
                connection.ensure_selected(remote_name).await?;
            }
            action(&mut connection).await
        }
        .await;
        self.beat();
        if !connection.is_poisoned() && !matches!(result, Err(Error::Network(_) | Error::Auth)) {
            self.keep_connection(connection);
        }
        result
    }

    async fn reclassify_older_messages(&mut self, mailbox: &Mailbox) -> Result<()> {
        for _ in 0..RECLASSIFY_BATCHES {
            let store = self.store.clone();
            let mailbox_id = mailbox.id;
            let uids = run_bg_blocking(&self.bg_blocking, move || {
                store.uids_with_unknown_signals(mailbox_id, FETCH_BATCH_SIZE)
            })
            .await?;
            if uids.is_empty() {
                break;
            }
            let summaries = self
                .with_imap(Some(&mailbox.remote_name), async |connection| {
                    connection.fetch_summaries(&uids).await
                })
                .await?;
            let store = self.store.clone();
            let account_id = self.account.id.clone();
            let changed = run_bg_blocking(&self.bg_blocking, move || {
                let messages: Vec<FetchedMessage> =
                    summaries.into_iter().map(fetched_message).collect();
                store.reclassify(&account_id, mailbox_id, &uids, &messages)
            })
            .await?;
            if changed {
                self.events.mailboxes_changed([mailbox.id]);
            }
            self.serve_urgent().await;
        }
        Ok(())
    }

    async fn sync_mailbox_step(
        &mut self,
        mailbox: &Mailbox,
        force: bool,
        page: Option<usize>,
    ) -> Result<Option<PendingMailboxSync>> {
        let store = Arc::clone(&self.store);
        let events = self.events.clone();
        let account_id = self.account.id.clone();
        sync_mailbox_step_with(self, &store, &events, &account_id, mailbox, force, page).await
    }

    async fn finish_mailbox_sync(
        &mut self,
        mailbox: &Mailbox,
        pending: PendingMailboxSync,
    ) -> Result<()> {
        let store = Arc::clone(&self.store);
        let events = self.events.clone();
        let account_id = self.account.id.clone();
        finish_mailbox_sync_with(self, &store, &events, &account_id, mailbox, pending).await
    }

    async fn search_remote(
        &mut self,
        query: &str,
        mailbox_ids: &[i64],
        max_total: usize,
        is_cancelled: impl Fn() -> bool,
    ) -> Result<u32> {
        let parsed = ParsedSearchQuery::parse(query);
        if parsed.is_empty() || max_total == 0 {
            return Ok(0);
        }
        let store = Arc::clone(&self.store);
        let account_id = self.account.id.clone();
        let (account_mailboxes, synced_mailbox_ids) = {
            let store = Arc::clone(&store);
            let account_id = account_id.clone();
            run_blocking(move || {
                let mailboxes = store.list_mailboxes(Some(&account_id))?;
                let synced = store.synced_mailbox_ids(&account_id)?;
                Ok((mailboxes, synced))
            })
            .await?
        };
        let targets =
            select_remote_search_mailboxes(&account_mailboxes, mailbox_ids, &synced_mailbox_ids);
        if targets.is_empty() {
            return Ok(0);
        }
        let events = self.events.clone();
        search_remote_mailboxes_with(
            self,
            &store,
            &events,
            &account_id,
            &targets,
            &parsed,
            max_total,
            is_cancelled,
        )
        .await
    }

    async fn fetch_raw(&mut self, email_id: i64) -> Result<Vec<u8>> {
        let store = self.store.clone();
        let (remote_name, uid) = run_blocking(move || store.fetch_location(email_id)).await?;
        self.with_imap(Some(&remote_name), async |connection| {
            connection.fetch_raw(uid).await
        })
        .await
    }

    async fn fetch_body(&mut self, email_id: i64) -> Result<RenderedBody> {
        let store = self.store.clone();
        let events = self.events.clone();
        fetch_body_with(
            self,
            &store,
            &events,
            email_id,
            SELECTIVE_BODY_FETCH_THRESHOLD_BYTES,
        )
        .await
    }

    pub(crate) async fn fetch_body_direct(
        account: &Account,
        secret: &Secret,
        tokens: &TokenCache,
        store: &Arc<Store>,
        events: &Events,
        email_id: i64,
    ) -> Result<RenderedBody> {
        enum DirectBodyLookup {
            Cached(Box<RenderedBody>),
            Remote(String, u32, u64),
        }
        let store_for_lookup = store.clone();
        let lookup = run_blocking(move || {
            if let Some(body) = store_for_lookup.body(email_id)? {
                return Ok(DirectBodyLookup::Cached(Box::new(body)));
            }
            let (remote_name, uid, size) = store_for_lookup.fetch_location_with_size(email_id)?;
            Ok(DirectBodyLookup::Remote(remote_name, uid, size))
        })
        .await?;
        let (remote_name, uid, size) = match lookup {
            DirectBodyLookup::Cached(body) => return Ok(*body),
            DirectBodyLookup::Remote(remote_name, uid, size) => (remote_name, uid, size),
        };
        let credential = credentials::credential(account, secret, tokens, events).await?;
        let deadline = Instant::now() + BODY_FETCH_TIMEOUT;
        let fetched = tokio::time::timeout_at(deadline.into(), async {
            let mut connection =
                proto_imap::connect(&account.imap, &account.username, &credential).await?;
            connection.ensure_selected(&remote_name).await?;
            let mut direct_client = DirectBodyFetchClient(&mut connection);
            let fetched = fetch_body_payload(
                &mut direct_client,
                &remote_name,
                uid,
                size,
                SELECTIVE_BODY_FETCH_THRESHOLD_BYTES,
                deadline,
            )
            .await;
            tokio::spawn(async move {
                connection.logout().await;
            });
            fetched
        })
        .await
        .map_err(|_| Error::Network("body fetch timed out".into()))??;
        save_fetched_body(store, events, email_id, fetched).await
    }

    async fn save_attachment(
        &mut self,
        email_id: i64,
        index: u32,
        directory: PathBuf,
    ) -> Result<String> {
        let store = self.store.clone();
        save_attachment_with(self, &store, email_id, index, &directory).await
    }

    async fn save_attachments(
        &mut self,
        email_id: i64,
        indices: &[u32],
        directory: PathBuf,
        skip_cache_check: bool,
    ) -> Result<Vec<Result<String>>> {
        let store = self.store.clone();
        save_attachments_with_cache_mode(
            self,
            &store,
            email_id,
            indices,
            &directory,
            !skip_cache_check,
        )
        .await
    }

    async fn save_source(&mut self, email_id: i64, directory: PathBuf) -> Result<String> {
        let raw = self.fetch_raw(email_id).await?;
        let store = self.store.clone();
        run_blocking(move || {
            let subject = store.reply_context(email_id)?.subject.unwrap_or_default();
            let name: String = subject.trim().chars().take(60).collect();
            let filename = if name.is_empty() {
                "message".to_owned()
            } else {
                name
            };
            crate::write_contained_file(
                &directory,
                &format!("{email_id}-source"),
                &format!("{filename}.txt"),
                &raw,
            )
        })
        .await
    }

    pub async fn drain_operations(&mut self) -> Result<Vec<i64>> {
        if !self.has_secret() {
            return Ok(Vec::new());
        }
        let mut changed_mailboxes = HashSet::new();
        let mut drafts_saved = false;
        let mut completed = false;
        let store = self.store.clone();
        let account_id = self.account.id.clone();
        let now = now_millis();
        let due = run_bg_blocking(&self.bg_blocking, move || {
            store.due_operations(&account_id, now)
        })
        .await?;
        for pending in due {
            let is_send = pending.kind == "send";
            let store = self.store.clone();
            let pending_id = pending.id;
            let Some((payload, failed_count)) = run_bg_blocking(&self.bg_blocking, move || {
                let Some(payload) = store.begin_operation(pending_id)? else {
                    return Ok(None);
                };
                let failed_count = if is_send {
                    store.failed_send_count(None).unwrap_or(0)
                } else {
                    0
                };
                Ok(Some((payload, failed_count)))
            })
            .await?
            else {
                continue;
            };
            let Ok(mut operation) = serde_json::from_str::<Operation>(&payload) else {
                let store = self.store.clone();
                let failed_count = run_bg_blocking(&self.bg_blocking, move || {
                    store.fail_operation(pending_id, "unreadable operation")?;
                    Ok(if is_send {
                        store.failed_send_count(None).unwrap_or(1)
                    } else {
                        0
                    })
                })
                .await?;
                if is_send {
                    crate::emit_outbox_failed_raw(
                        &self.events,
                        pending.id,
                        self.account.id.clone(),
                        None,
                        &[],
                        "unreadable operation".into(),
                        failed_count,
                    );
                }
                continue;
            };
            if is_send {
                crate::emit_outbox_changed(
                    &self.events,
                    Some(self.account.id.clone()),
                    failed_count,
                );
            }
            let reused = self.connection.is_some();
            let mut result = self
                .execute(pending.id, &mut operation, &mut changed_mailboxes)
                .await;
            if reused && self.connection.is_none() && matches!(result, Err(Error::Network(_))) {
                result = self
                    .execute(pending.id, &mut operation, &mut changed_mailboxes)
                    .await;
            }
            match result {
                Ok(()) => {
                    if let Operation::AppendDraft { message_id, .. } = &operation {
                        drafts_saved = true;
                        if let Some(id) = message_id {
                            self.pending_draft_message_ids.push(id.clone());
                        }
                    }
                    let store = self.store.clone();
                    let failed_count = run_bg_blocking(&self.bg_blocking, move || {
                        store.complete_operation(pending_id)?;
                        Ok(if is_send {
                            store.failed_send_count(None).unwrap_or(0)
                        } else {
                            0
                        })
                    })
                    .await?;
                    if is_send {
                        crate::emit_outbox_changed(
                            &self.events,
                            Some(self.account.id.clone()),
                            failed_count,
                        );
                    }
                    completed = true;
                }
                Err(error @ (Error::Network(_) | Error::Auth)) => {
                    let attempts = pending.attempts + 1;
                    self.postpone_operation_and_notify(
                        pending_id,
                        attempts,
                        error.to_string(),
                        is_send,
                    )
                    .await?;
                    return Err(error);
                }
                Err(error) => {
                    let attempts = pending.attempts + 1;
                    if attempts >= MAX_ATTEMPTS
                        || matches!(
                            error,
                            Error::Server(_) | Error::InvalidInput(_) | Error::NotFound
                        )
                    {
                        let store = self.store.clone();
                        let error_text = error.to_string();
                        let detail_for_store = error_text.clone();
                        let send_info = match operation {
                            Operation::Send {
                                raw,
                                subject,
                                recipients,
                                ..
                            } => Some((raw, subject, recipients)),
                            _ => None,
                        };
                        let (send_meta, failed_count) =
                            run_bg_blocking(&self.bg_blocking, move || {
                                store.fail_operation(pending_id, &detail_for_store)?;
                                match send_info {
                                    Some((raw, subject, recipients)) => {
                                        let failed_subject = match subject {
                                            Some(subject) => Some(subject),
                                            None => crate::legacy_subject_from_raw(
                                                &store, pending_id, &raw,
                                            ),
                                        };
                                        let failed_count =
                                            store.failed_send_count(None).unwrap_or(1);
                                        Ok((Some((failed_subject, recipients)), failed_count))
                                    }
                                    None => Ok((None, 0)),
                                }
                            })
                            .await?;
                        self.events.emit(CoreEvent::OpFailed {
                            account_id: self.account.id.clone(),
                            message: error_text.clone(),
                        });
                        if let Some((failed_subject, recipients)) = send_meta {
                            crate::emit_outbox_failed_raw(
                                &self.events,
                                pending.id,
                                self.account.id.clone(),
                                failed_subject,
                                &recipients,
                                error_text,
                                failed_count,
                            );
                        }
                    } else {
                        self.postpone_operation_and_notify(
                            pending_id,
                            attempts,
                            error.to_string(),
                            is_send,
                        )
                        .await?;
                    }
                }
            }
        }
        if completed && self.failed {
            self.failed = false;
            self.set_status(SyncStatus::Idle {
                last_synced_at: self.synced_at,
            });
        }
        if changed_mailboxes.is_empty() && !drafts_saved {
            return Ok(Vec::new());
        }
        let store = self.store.clone();
        let account_id = self.account.id.clone();
        run_bg_blocking(&self.bg_blocking, move || {
            for mailbox_id in &changed_mailboxes {
                if let Ok(mut state) = store.mailbox_sync_state(*mailbox_id) {
                    state.synced_at = None;
                    store.save_mailbox_sync_state(*mailbox_id, &state)?;
                }
            }
            if !drafts_saved {
                return Ok(Vec::new());
            }
            Ok(store
                .mailbox_by_role(&account_id, MailboxRole::Drafts)?
                .map(|drafts| drafts.id)
                .into_iter()
                .collect())
        })
        .await
    }

    async fn locate_on_server(
        &mut self,
        sources: &[Source],
    ) -> Result<(Vec<Source>, HashMap<i64, String>)> {
        let store = Arc::clone(&self.store);
        locate_on_server_with(self, &store, sources).await
    }

    async fn execute(
        &mut self,
        op_id: i64,
        operation: &mut Operation,
        changed_mailboxes: &mut HashSet<i64>,
    ) -> Result<()> {
        match operation {
            Operation::SetKeywords {
                email_ids,
                add,
                remove,
            } => {
                let store = self.store.clone();
                let ids = email_ids.clone();
                let grouped = run_bg_blocking(&self.bg_blocking, move || {
                    let locations = store.locations(&ids)?;
                    let sources: Vec<Source> = locations.into_iter().map(Source::from).collect();
                    let mut out = Vec::new();
                    for (mailbox_id, uids) in group_by_mailbox(&sources) {
                        let remote_name = store.mailbox(mailbox_id)?.remote_name;
                        out.push((mailbox_id, remote_name, uids));
                    }
                    Ok(out)
                })
                .await?;
                for (mailbox_id, remote_name, uids) in grouped {
                    let (added_custom, added_standard): (
                        Vec<mail_model::Keyword>,
                        Vec<mail_model::Keyword>,
                    ) = add
                        .iter()
                        .copied()
                        .partition(|keyword| keyword.is_custom_keyword());
                    let (removed_custom, removed_standard): (
                        Vec<mail_model::Keyword>,
                        Vec<mail_model::Keyword>,
                    ) = remove
                        .iter()
                        .copied()
                        .partition(|keyword| keyword.is_custom_keyword());
                    let added_standard_flags: Vec<&str> = added_standard
                        .iter()
                        .map(|keyword| keyword.imap_flag())
                        .collect();
                    let removed_standard_flags: Vec<&str> = removed_standard
                        .iter()
                        .map(|keyword| keyword.imap_flag())
                        .collect();
                    let added_custom_flags: Vec<&str> = added_custom
                        .iter()
                        .map(|keyword| keyword.imap_flag())
                        .collect();
                    let removed_custom_flags: Vec<&str> = removed_custom
                        .iter()
                        .map(|keyword| keyword.imap_flag())
                        .collect();
                    self.with_imap(Some(&remote_name), async |connection| {
                        if !added_standard_flags.is_empty() {
                            connection
                                .store_flags(&uids, true, &added_standard_flags)
                                .await?;
                        }
                        if !removed_standard_flags.is_empty() {
                            connection
                                .store_flags(&uids, false, &removed_standard_flags)
                                .await?;
                        }
                        if connection.selected_supports_pinned_keyword() {
                            if !added_custom_flags.is_empty() {
                                match connection
                                    .store_flags(&uids, true, &added_custom_flags)
                                    .await
                                {
                                    Ok(()) | Err(Error::Server(_)) => {}
                                    Err(err) => return Err(err),
                                }
                            }
                            if !removed_custom_flags.is_empty() {
                                match connection
                                    .store_flags(&uids, false, &removed_custom_flags)
                                    .await
                                {
                                    Ok(()) | Err(Error::Server(_)) => {}
                                    Err(err) => return Err(err),
                                }
                            }
                        }
                        Ok(())
                    })
                    .await?;
                    changed_mailboxes.insert(mailbox_id);
                }
                Ok(())
            }
            Operation::Move {
                sources,
                target_mailbox_id,
            } => {
                let store = self.store.clone();
                let target_id = *target_mailbox_id;
                let (target, mut target_never_synced) =
                    run_bg_blocking(&self.bg_blocking, move || {
                        let target = store.mailbox(target_id)?.remote_name;
                        let never_synced = store
                            .mailbox_sync_state(target_id)
                            .map(|state| state.uidvalidity.is_none() && state.synced_at.is_none())
                            .unwrap_or(false);
                        Ok((target, never_synced))
                    })
                    .await?;
                let (sources, remote_names) = self.locate_on_server(sources).await?;
                for (mailbox_id, mailbox_sources) in group_sources_by_mailbox(&sources) {
                    let remote_name = remote_names.get(&mailbox_id).ok_or(Error::NotFound)?;
                    let (created, current_validity, had_stale) = self
                        .with_imap(Some(remote_name), async |connection| {
                            move_selected_mailbox_sources(
                                connection,
                                &mailbox_sources,
                                &target,
                                target_never_synced,
                            )
                            .await
                        })
                        .await?;
                    if had_stale {
                        let store = self.store.clone();
                        let account_id = self.account.id.clone();
                        run_bg_blocking(&self.bg_blocking, move || {
                            reset_mailbox_uidvalidity(
                                &store,
                                &account_id,
                                mailbox_id,
                                current_validity,
                            )
                        })
                        .await?;
                    }
                    if created {
                        target_never_synced = false;
                    }
                    changed_mailboxes.insert(mailbox_id);
                }
                changed_mailboxes.insert(*target_mailbox_id);
                Ok(())
            }
            Operation::Delete { sources } => {
                let (sources, remote_names) = self.locate_on_server(sources).await?;
                for (mailbox_id, mailbox_sources) in group_sources_by_mailbox(&sources) {
                    let remote_name = remote_names.get(&mailbox_id).ok_or(Error::NotFound)?;
                    let (current_validity, had_stale) = self
                        .with_imap(Some(remote_name), async |connection| {
                            delete_selected_mailbox_sources(connection, &mailbox_sources).await
                        })
                        .await?;
                    if had_stale {
                        let store = self.store.clone();
                        let account_id = self.account.id.clone();
                        run_bg_blocking(&self.bg_blocking, move || {
                            reset_mailbox_uidvalidity(
                                &store,
                                &account_id,
                                mailbox_id,
                                current_validity,
                            )
                        })
                        .await?;
                    }
                    changed_mailboxes.insert(mailbox_id);
                }
                Ok(())
            }
            Operation::EmptyMailbox { mailbox_id } => {
                let mailbox_id = *mailbox_id;
                let store = self.store.clone();
                let remote_name = run_bg_blocking(&self.bg_blocking, move || {
                    let mailbox = store.mailbox(mailbox_id)?;
                    if !matches!(mailbox.role, Some(MailboxRole::Trash | MailboxRole::Junk)) {
                        return Err(Error::InvalidInput(
                            "only trash or junk mailboxes can be emptied".into(),
                        ));
                    }
                    Ok(mailbox.remote_name)
                })
                .await?;
                self.with_imap(None, async |connection| {
                    let selected = connection.select(&remote_name).await?;
                    if selected.messages > 0 {
                        connection.purge_mailbox().await?;
                    }
                    Ok(())
                })
                .await?;
                changed_mailboxes.insert(mailbox_id);
                Ok(())
            }
            Operation::Send { .. } => {
                let store = self.store.clone();
                let store_for_load = self.store.clone();
                let account_id = self.account.id.clone();
                let (inline_raw, follow_up_registration) = match operation {
                    Operation::Send {
                        raw,
                        message_id,
                        follow_up_at,
                        ..
                    } => (raw.clone(), message_id.clone().zip(*follow_up_at)),
                    _ => (String::new(), None),
                };
                let (sent_mailbox, raw_bytes) = run_bg_blocking(&self.bg_blocking, move || {
                    let sent = store_for_load.mailbox_by_role(&account_id, MailboxRole::Sent)?;
                    let raw_bytes: Arc<[u8]> =
                        operations::load_raw(&store_for_load, op_id, &inline_raw)?.into();
                    Ok((sent, raw_bytes))
                })
                .await?;
                let account = self.account.clone();
                let secret = self.secret.clone();
                let smtp_secret = self.smtp_secret.clone();
                let tokens = self.tokens.clone();
                let events = self.events.clone();
                let store_for_follow_up = self.store.clone();
                let bg_for_follow_up = self.bg_blocking.clone();
                let graph_raw = Arc::clone(&raw_bytes);
                let appended = execute_send_with(
                    &store,
                    op_id,
                    operation,
                    &raw_bytes,
                    async |envelope_from, recipients, raw_bytes| {
                        let override_secret = smtp_secret
                            .read()
                            .unwrap_or_else(|poisoned| poisoned.into_inner())
                            .clone();
                        let credential = match override_secret {
                            Some(password) => Credential::Password(password),
                            None => {
                                credentials::credential(&account, &secret, &tokens, &events).await?
                            }
                        };
                        let sent = proto_smtp::send(
                            &account.smtp,
                            account.outgoing_username(),
                            &credential,
                            envelope_from,
                            recipients,
                            raw_bytes,
                        )
                        .await;
                        let filed_by_server = match sent {
                            Ok(()) => account.is_gmail(),
                            Err(error) if sends_through_graph(account.authentication, &error) => {
                                let token =
                                    credentials::graph_token(&account, &secret, &tokens, &events)
                                        .await?;
                                let bcc_raw = Arc::clone(&graph_raw);
                                let bcc_recipients = recipients.to_vec();
                                let prefix = run_blocking(move || {
                                    Ok(mail_mime::bcc_header_prefix(&bcc_raw, &bcc_recipients))
                                })
                                .await?;
                                mail_auth::graph::send_mail(&token, prefix, graph_raw).await?;
                                true
                            }
                            Err(error) => return Err(error),
                        };
                        if let Some((message_id, remind_at)) = follow_up_registration.clone() {
                            let account_id = account.id.clone();
                            let store = store_for_follow_up.clone();
                            let changed = run_bg_blocking(&bg_for_follow_up, move || {
                                store.register_pending_follow_up(
                                    &account_id,
                                    &message_id,
                                    remind_at,
                                )
                            })
                            .await?;
                            if !changed.is_empty() {
                                events.mailboxes_changed(changed);
                            }
                        }
                        Ok(filed_by_server)
                    },
                    async |raw_bytes| {
                        let Some(sent) = &sent_mailbox else {
                            return Ok(false);
                        };
                        self.with_imap(None, async |connection| {
                            connection.append(&sent.remote_name, raw_bytes).await
                        })
                        .await?;
                        Ok(true)
                    },
                )
                .await?;
                if appended && let Some(sent) = sent_mailbox {
                    changed_mailboxes.insert(sent.id);
                }
                Ok(())
            }
            Operation::AppendSent { raw } => {
                let store = self.store.clone();
                let account_id = self.account.id.clone();
                let inline_raw = raw.clone();
                let Some((sent, raw_bytes)) = run_bg_blocking(&self.bg_blocking, move || {
                    let Some(sent) = store.mailbox_by_role(&account_id, MailboxRole::Sent)? else {
                        return Ok(None);
                    };
                    let raw_bytes = operations::load_raw(&store, op_id, &inline_raw)?;
                    Ok(Some((sent, raw_bytes)))
                })
                .await?
                else {
                    return Ok(());
                };
                self.with_imap(None, async |connection| {
                    connection.append(&sent.remote_name, &raw_bytes).await
                })
                .await?;
                changed_mailboxes.insert(sent.id);
                Ok(())
            }
            Operation::AppendDraft { raw, .. } => {
                let store = self.store.clone();
                let account_id = self.account.id.clone();
                let inline_raw = raw.clone();
                let Some((drafts, raw_bytes)) = run_bg_blocking(&self.bg_blocking, move || {
                    let Some(drafts) = store.mailbox_by_role(&account_id, MailboxRole::Drafts)?
                    else {
                        return Ok(None);
                    };
                    let raw_bytes = operations::load_raw(&store, op_id, &inline_raw)?;
                    Ok(Some((drafts, raw_bytes)))
                })
                .await?
                else {
                    return Ok(());
                };
                self.with_imap(None, async |connection| {
                    connection
                        .append_draft(&drafts.remote_name, &raw_bytes)
                        .await
                })
                .await?;
                changed_mailboxes.insert(drafts.id);
                Ok(())
            }
        }
    }

    async fn emit_pending_saved_drafts(&mut self) {
        if self.pending_draft_message_ids.is_empty() {
            return;
        }
        let pending = std::mem::take(&mut self.pending_draft_message_ids);
        let store = self.store.clone();
        let account_id = self.account.id.clone();
        let Ok((resolved, remaining)) = run_bg_blocking(&self.bg_blocking, move || {
            let Ok(Some(drafts)) = store.mailbox_by_role(&account_id, MailboxRole::Drafts) else {
                return Ok((Vec::new(), pending));
            };
            let mut resolved = Vec::new();
            let mut remaining = Vec::new();
            for message_id in pending {
                match store.email_id_by_message_id(&account_id, drafts.id, &message_id) {
                    Ok(Some(email_id)) => resolved.push(email_id),
                    _ => remaining.push(message_id),
                }
            }
            Ok((resolved, remaining))
        })
        .await
        else {
            return;
        };
        for email_id in resolved {
            self.events.emit(CoreEvent::DraftSaved {
                account_id: self.account.id.clone(),
                email_id,
            });
        }
        self.pending_draft_message_ids = remaining;
    }
}

fn fetched_message(summary: proto_imap::FetchedSummary) -> FetchedMessage {
    let mut headers = mail_mime::parse_summary(&summary.header, &summary.text);
    if let Some(has_attachment) = summary.has_attachment {
        headers.has_attachment = has_attachment;
    }
    if let Some(has_calendar) = summary.has_calendar {
        headers.has_calendar = has_calendar;
    }
    if let Some(preview) = &summary.preview {
        headers.preview = mail_mime::server_preview(preview);
    }
    FetchedMessage {
        uid: summary.uid,
        flags: summary.flags,
        internal_date: summary.internal_date,
        size: summary.size,
        headers,
    }
}

async fn save_rendered_body(
    store: &Arc<Store>,
    events: &Events,
    email_id: i64,
    body: RenderedBody,
) -> Result<RenderedBody> {
    let store = Arc::clone(store);
    let (body, changed_mailboxes) = run_blocking(move || {
        let changed_mailboxes = store.save_body(email_id, &body)?;
        Ok((body, changed_mailboxes))
    })
    .await?;
    if !changed_mailboxes.is_empty() {
        events.mailboxes_changed(changed_mailboxes);
    }
    Ok(body)
}

async fn render_and_save_body(
    store: &Arc<Store>,
    events: &Events,
    email_id: i64,
    raw: Vec<u8>,
) -> Result<RenderedBody> {
    let body = run_blocking(move || mail_mime::render(&raw)).await?;
    save_rendered_body(store, events, email_id, body).await
}

enum FetchedBodyPayload {
    Raw(Vec<u8>),
    Parts {
        headers: Vec<u8>,
        parts: Vec<mail_mime::PartDescriptor>,
        sections: HashMap<String, Vec<u8>>,
    },
}

async fn save_fetched_body(
    store: &Arc<Store>,
    events: &Events,
    email_id: i64,
    payload: FetchedBodyPayload,
) -> Result<RenderedBody> {
    match payload {
        FetchedBodyPayload::Raw(raw) => render_and_save_body(store, events, email_id, raw).await,
        FetchedBodyPayload::Parts {
            headers,
            parts,
            sections,
        } => {
            let body =
                run_blocking(move || mail_mime::render_from_parts(&headers, &parts, &sections))
                    .await?;
            save_rendered_body(store, events, email_id, body).await
        }
    }
}

trait BodyFetchClient {
    async fn fetch_body_structure_with_timeout(
        &mut self,
        remote_name: &str,
        uid: u32,
        timeout: Duration,
    ) -> Result<Option<Vec<BodyPart>>>;
    async fn fetch_sections_with_timeout(
        &mut self,
        remote_name: &str,
        uid: u32,
        sections: &[&str],
        timeout: Duration,
    ) -> Result<HashMap<String, Result<Vec<u8>>>>;
    async fn fetch_raw_with_timeout(
        &mut self,
        remote_name: &str,
        uid: u32,
        timeout: Duration,
    ) -> Result<Vec<u8>>;
}

impl BodyFetchClient for Worker {
    async fn fetch_body_structure_with_timeout(
        &mut self,
        remote_name: &str,
        uid: u32,
        timeout: Duration,
    ) -> Result<Option<Vec<BodyPart>>> {
        if let Some(position) = self
            .bodystructure_cache
            .iter()
            .position(|((mailbox, cached_uid), _)| mailbox == remote_name && *cached_uid == uid)
            && let Some((key, parts)) = self.bodystructure_cache.remove(position)
        {
            let cloned = parts.clone();
            self.bodystructure_cache.push_back((key, parts));
            return Ok(Some(cloned));
        }
        let fetched = self
            .with_imap(Some(remote_name), async |connection| {
                connection
                    .fetch_body_structure_with_timeout(uid, timeout)
                    .await
            })
            .await?;
        if let Some(parts) = fetched {
            if self.bodystructure_cache.len() >= MAX_CACHED_BODYSTRUCTURES {
                self.bodystructure_cache.pop_front();
            }
            self.bodystructure_cache
                .push_back(((remote_name.to_owned(), uid), parts.clone()));
            return Ok(Some(parts));
        }
        Ok(None)
    }

    async fn fetch_sections_with_timeout(
        &mut self,
        remote_name: &str,
        uid: u32,
        sections: &[&str],
        timeout: Duration,
    ) -> Result<HashMap<String, Result<Vec<u8>>>> {
        self.with_imap(Some(remote_name), async |connection| {
            connection
                .fetch_sections_with_timeout(uid, sections, timeout)
                .await
        })
        .await
    }

    async fn fetch_raw_with_timeout(
        &mut self,
        remote_name: &str,
        uid: u32,
        timeout: Duration,
    ) -> Result<Vec<u8>> {
        self.with_imap(Some(remote_name), async |connection| {
            connection.fetch_raw_with_timeout(uid, timeout).await
        })
        .await
    }
}

struct DirectBodyFetchClient<'a>(&'a mut ImapConnection);

impl BodyFetchClient for DirectBodyFetchClient<'_> {
    async fn fetch_body_structure_with_timeout(
        &mut self,
        _remote_name: &str,
        uid: u32,
        timeout: Duration,
    ) -> Result<Option<Vec<BodyPart>>> {
        self.0.fetch_body_structure_with_timeout(uid, timeout).await
    }

    async fn fetch_sections_with_timeout(
        &mut self,
        _remote_name: &str,
        uid: u32,
        sections: &[&str],
        timeout: Duration,
    ) -> Result<HashMap<String, Result<Vec<u8>>>> {
        self.0
            .fetch_sections_with_timeout(uid, sections, timeout)
            .await
    }

    async fn fetch_raw_with_timeout(
        &mut self,
        _remote_name: &str,
        uid: u32,
        timeout: Duration,
    ) -> Result<Vec<u8>> {
        self.0.fetch_raw_with_timeout(uid, timeout).await
    }
}

fn is_encrypted_mime_type(mime_type: &str) -> bool {
    mime_type.eq_ignore_ascii_case("multipart/encrypted")
        || mime_type.eq_ignore_ascii_case("application/pkcs7-mime")
        || mime_type.eq_ignore_ascii_case("application/x-pkcs7-mime")
        || mime_type.eq_ignore_ascii_case("application/pgp-encrypted")
}

fn header_is_multipart_encrypted(headers: &[u8]) -> bool {
    let text = String::from_utf8_lossy(headers).to_ascii_lowercase();
    text.contains("multipart/encrypted")
}

fn is_selective_body_eligible(parts: &[BodyPart]) -> bool {
    !parts.is_empty()
        && !parts.iter().any(|part| {
            is_tnef_mime_type(&part.mime_type)
                || part.filename.as_deref().is_some_and(is_tnef_filename)
                || is_encrypted_mime_type(&part.mime_type)
        })
}

fn is_calendar_body_part(part: &BodyPart) -> bool {
    part.mime_type.eq_ignore_ascii_case("text/calendar")
        || part.mime_type.eq_ignore_ascii_case("application/ics")
        || part.filename.as_deref().is_some_and(|name| {
            mail_mime::decode_filename(name)
                .to_ascii_lowercase()
                .ends_with(".ics")
        })
}

fn is_eligible_inline_image_part(part: &BodyPart) -> bool {
    part.mime_type
        .split_once('/')
        .is_some_and(|(ty, _)| ty.eq_ignore_ascii_case("image"))
        && part
            .content_id
            .as_deref()
            .is_some_and(|content_id| !content_id.is_empty())
        && mail_mime::estimate_decoded_size(part.octets, &part.transfer_encoding)
            <= mail_mime::INLINE_IMAGE_LIMIT as u64
}

fn select_body_fetch_sections(parts: &[BodyPart]) -> (Vec<&str>, Vec<&str>) {
    let mut sections = Vec::with_capacity(parts.len() + 1);
    let mut required_body_sections = Vec::new();
    sections.push("HEADER");
    for part in parts {
        let is_body_text = !part.is_attachment
            && (part.mime_type.eq_ignore_ascii_case("text/plain")
                || part.mime_type.eq_ignore_ascii_case("text/html"));
        if is_body_text {
            sections.push(part.section.as_str());
            required_body_sections.push(part.section.as_str());
        } else if is_calendar_body_part(part) || is_eligible_inline_image_part(part) {
            sections.push(part.section.as_str());
        }
    }
    (sections, required_body_sections)
}

fn body_part_to_descriptor(part: &BodyPart) -> mail_mime::PartDescriptor {
    mail_mime::PartDescriptor {
        section: part.section.clone(),
        mime_type: part.mime_type.clone(),
        transfer_encoding: part.transfer_encoding.clone(),
        charset: part.charset.clone(),
        disposition: part.disposition.clone(),
        filename: part.filename.clone(),
        content_id: part.content_id.clone(),
        octets: part.octets,
        is_attachment: part.is_attachment,
    }
}

fn remaining_body_timeout(deadline: Instant) -> Result<Duration> {
    let remaining = deadline.saturating_duration_since(Instant::now());
    if remaining.is_zero() {
        Err(Error::Network("body fetch timed out".into()))
    } else {
        Ok(remaining)
    }
}

async fn fetch_body_payload<C: BodyFetchClient>(
    client: &mut C,
    remote_name: &str,
    uid: u32,
    size: u64,
    threshold_bytes: u64,
    deadline: Instant,
) -> Result<FetchedBodyPayload> {
    if size > 0 && size <= threshold_bytes {
        let raw = client
            .fetch_raw_with_timeout(remote_name, uid, remaining_body_timeout(deadline)?)
            .await?;
        return Ok(FetchedBodyPayload::Raw(raw));
    }

    match client
        .fetch_body_structure_with_timeout(remote_name, uid, remaining_body_timeout(deadline)?)
        .await
    {
        Ok(Some(parts)) if is_selective_body_eligible(&parts) => {
            let (sections, required_sections) = select_body_fetch_sections(&parts);
            match client
                .fetch_sections_with_timeout(
                    remote_name,
                    uid,
                    &sections,
                    remaining_body_timeout(deadline)?,
                )
                .await
            {
                Ok(mut fetched) => {
                    let header_bytes = fetched.remove("HEADER").and_then(Result::ok);
                    if let Some(headers) = header_bytes
                        && !header_is_multipart_encrypted(&headers)
                    {
                        let mut section_map = HashMap::with_capacity(fetched.len());
                        for (section, outcome) in fetched {
                            if let Ok(bytes) = outcome {
                                section_map.insert(section, bytes);
                            }
                        }
                        let all_required_present = required_sections
                            .iter()
                            .all(|section| section_map.contains_key(*section));
                        if all_required_present {
                            let descriptors = parts.iter().map(body_part_to_descriptor).collect();
                            return Ok(FetchedBodyPayload::Parts {
                                headers,
                                parts: descriptors,
                                sections: section_map,
                            });
                        }
                    }
                }
                Err(Error::Network(ref message)) if message.contains("during parsing") => {}
                Err(Error::Server(ref message)) if message.contains("during parsing") => {}
                Err(error @ (Error::Auth | Error::Network(_))) => return Err(error),
                Err(_) => {}
            }
        }
        Err(Error::Network(ref message)) if message.contains("during parsing") => {}
        Err(Error::Server(ref message)) if message.contains("during parsing") => {}
        Err(error @ (Error::Auth | Error::Network(_))) => return Err(error),
        Ok(None) | Ok(Some(_)) | Err(_) => {}
    }

    let raw = client
        .fetch_raw_with_timeout(remote_name, uid, remaining_body_timeout(deadline)?)
        .await?;
    Ok(FetchedBodyPayload::Raw(raw))
}

async fn fetch_body_with<C: BodyFetchClient>(
    client: &mut C,
    store: &Arc<Store>,
    events: &Events,
    email_id: i64,
    threshold_bytes: u64,
) -> Result<RenderedBody> {
    enum BodyLookup {
        Cached(Box<RenderedBody>),
        Remote(String, u32, u64),
    }
    let store_for_lookup = store.clone();
    let lookup = run_blocking(move || {
        if let Some(body) = store_for_lookup.body(email_id)? {
            return Ok(BodyLookup::Cached(Box::new(body)));
        }
        let (remote_name, uid, size) = store_for_lookup.fetch_location_with_size(email_id)?;
        Ok(BodyLookup::Remote(remote_name, uid, size))
    })
    .await?;
    let (remote_name, uid, size) = match lookup {
        BodyLookup::Cached(body) => return Ok(*body),
        BodyLookup::Remote(remote_name, uid, size) => (remote_name, uid, size),
    };
    let deadline = Instant::now() + BODY_FETCH_TIMEOUT;
    let payload = tokio::time::timeout_at(
        deadline.into(),
        fetch_body_payload(client, &remote_name, uid, size, threshold_bytes, deadline),
    )
    .await
    .map_err(|_| Error::Network("body fetch timed out".into()))??;
    save_fetched_body(store, events, email_id, payload).await
}

fn retry_on_new_connection<T>(result: &Result<T>) -> bool {
    matches!(result, Err(Error::NotFound | Error::Network(_)))
}

fn newest_unclaimed(
    mailbox_id: i64,
    found: Vec<u32>,
    claimed: &mut HashSet<(i64, u32)>,
) -> Option<u32> {
    let uid = found
        .into_iter()
        .filter(|uid| !claimed.contains(&(mailbox_id, *uid)))
        .max()?;
    claimed.insert((mailbox_id, uid));
    Some(uid)
}

fn group_by_mailbox(sources: &[Source]) -> BTreeMap<i64, Vec<u32>> {
    let mut groups: BTreeMap<i64, Vec<u32>> = BTreeMap::new();
    for source in sources {
        if let Some(uid) = source.uid {
            groups.entry(source.mailbox_id).or_default().push(uid);
        }
    }
    groups
}

fn group_sources_by_mailbox(sources: &[Source]) -> BTreeMap<i64, Vec<Source>> {
    let mut groups: BTreeMap<i64, Vec<Source>> = BTreeMap::new();
    for source in sources {
        if source.uid.is_some() {
            groups.entry(source.mailbox_id).or_default().push(*source);
        }
    }
    groups
}

trait SelectedMailboxMutationClient {
    fn selected_uid_validity(&self) -> Option<u32>;
    async fn move_messages(&mut self, uids: &[u32], target: &str) -> Result<()>;
    async fn create_mailbox(&mut self, remote_name: &str) -> Result<()>;
    async fn delete_messages(&mut self, uids: &[u32]) -> Result<()>;
}

impl SelectedMailboxMutationClient for ImapConnection {
    fn selected_uid_validity(&self) -> Option<u32> {
        ImapConnection::selected_uid_validity(self)
    }

    async fn move_messages(&mut self, uids: &[u32], target: &str) -> Result<()> {
        ImapConnection::move_messages(self, uids, target).await
    }

    async fn create_mailbox(&mut self, remote_name: &str) -> Result<()> {
        ImapConnection::create_mailbox(self, remote_name).await
    }

    async fn delete_messages(&mut self, uids: &[u32]) -> Result<()> {
        ImapConnection::delete_messages(self, uids).await
    }
}

async fn move_selected_mailbox_sources<C: SelectedMailboxMutationClient>(
    connection: &mut C,
    mailbox_sources: &[Source],
    target: &str,
    target_never_synced: bool,
) -> Result<(bool, Option<u32>, bool)> {
    let current_validity = connection.selected_uid_validity();
    let (uids, had_stale) = valid_uids_for_generation(mailbox_sources, current_validity);
    if uids.is_empty() {
        return Ok((false, current_validity, had_stale));
    }
    let created = match connection.move_messages(&uids, target).await {
        Ok(()) => false,
        Err(Error::Server(message))
            if target_never_synced || is_missing_mailbox_error(&message) =>
        {
            if let Err(create_err) = connection.create_mailbox(target).await
                && !is_already_exists_error(&create_err)
            {
                return Err(create_err);
            }
            connection.move_messages(&uids, target).await?;
            true
        }
        Err(error) => return Err(error),
    };
    Ok((created, current_validity, had_stale))
}

async fn delete_selected_mailbox_sources<C: SelectedMailboxMutationClient>(
    connection: &mut C,
    mailbox_sources: &[Source],
) -> Result<(Option<u32>, bool)> {
    let current_validity = connection.selected_uid_validity();
    let (uids, had_stale) = valid_uids_for_generation(mailbox_sources, current_validity);
    if !uids.is_empty() {
        connection.delete_messages(&uids).await?;
    }
    Ok((current_validity, had_stale))
}

fn valid_uids_for_generation(
    sources: &[Source],
    current_uidvalidity: Option<u32>,
) -> (Vec<u32>, bool) {
    let mut uids = Vec::with_capacity(sources.len());
    let mut had_stale = false;
    for source in sources {
        let Some(uid) = source.uid else {
            continue;
        };
        if source.uidvalidity.is_some() && source.uidvalidity != current_uidvalidity {
            had_stale = true;
            continue;
        }
        uids.push(uid);
    }
    (uids, had_stale)
}

fn reset_mailbox_uidvalidity(
    store: &Store,
    account_id: &str,
    mailbox_id: i64,
    new_uidvalidity: Option<u32>,
) -> Result<()> {
    store.remove_uids(mailbox_id, &store.local_uids(mailbox_id)?)?;
    store.clear_ignored_uids(mailbox_id)?;
    operations::invalidate_mailbox_uids(store, account_id, mailbox_id, new_uidvalidity)
}

async fn execute_send_with<FSmtp, FAppend>(
    store: &Arc<Store>,
    op_id: i64,
    operation: &mut Operation,
    raw_bytes: &[u8],
    send_smtp: FSmtp,
    append_sent: FAppend,
) -> Result<bool>
where
    FSmtp: AsyncFnOnce(&str, &[String], &[u8]) -> Result<bool>,
    FAppend: AsyncFnOnce(&[u8]) -> Result<bool>,
{
    let needs_smtp = matches!(
        operation,
        Operation::Send { state, .. } if *state != operations::SendState::SmtpSent
    );
    if needs_smtp {
        if let Operation::Send { state, .. } = operation {
            *state = operations::SendState::Sending;
        }
        let store_for_update = store.clone();
        run_blocking(move || {
            operations::update_send_state(&store_for_update, op_id, operations::SendState::Sending)
        })
        .await?;
        let filed_by_server = {
            let Operation::Send {
                envelope_from,
                recipients,
                ..
            } = operation
            else {
                return Ok(false);
            };
            send_smtp(envelope_from, recipients, raw_bytes).await?
        };
        if let Operation::Send { state, .. } = operation {
            *state = operations::SendState::SmtpSent;
        }
        let store_for_update = store.clone();
        run_blocking(move || {
            operations::update_send_state(&store_for_update, op_id, operations::SendState::SmtpSent)
        })
        .await?;
        if filed_by_server {
            return Ok(true);
        }
    }
    if !matches!(operation, Operation::Send { .. }) {
        return Ok(false);
    }
    append_sent(raw_bytes).await
}

fn sends_through_graph(authentication: Authentication, error: &Error) -> bool {
    authentication == Authentication::Microsoft
        && matches!(error, Error::Server(message) if message.contains("5.7.139"))
}

fn is_missing_mailbox_error(message: &str) -> bool {
    let lower = message.to_ascii_lowercase();
    lower.contains("trycreate")
        || lower.contains("does not exist")
        || lower.contains("doesn't exist")
        || lower.contains("not exist")
        || lower.contains("no such")
        || lower.contains("not found")
        || lower.contains("nonexistent")
        || lower.contains("unknown mailbox")
        || message.contains("不存在")
}

fn is_already_exists_error(error: &Error) -> bool {
    match error {
        Error::Server(message) => {
            let lower = message.to_ascii_lowercase();
            lower.contains("alreadyexists")
                || lower.contains("already exists")
                || lower.contains("mailbox exists")
                || message.contains("已存在")
        }
        _ => false,
    }
}

fn reconciled_inbox_unread(
    server_unseen: u32,
    local_unseen: u32,
    unfetched_unseen: Option<u32>,
) -> u32 {
    match unfetched_unseen {
        Some(extra) if server_unseen > 0 => local_unseen.saturating_add(extra).min(server_unseen),
        Some(_) => 0,
        None => server_unseen,
    }
}

fn reconciled_sync_counts(
    is_inbox: bool,
    server_total: u32,
    server_unseen: u32,
    local_total: u32,
    local_unseen: u32,
    unfetched_unseen: Option<u32>,
) -> (u32, u32) {
    if is_inbox {
        let unread = reconciled_inbox_unread(server_unseen, local_unseen, unfetched_unseen);
        let unfetched = match unfetched_unseen {
            Some(extra) if server_unseen > 0 => extra,
            Some(_) => 0,
            None => server_unseen.saturating_sub(local_unseen),
        };
        (unread, unfetched)
    } else {
        let unread = if server_unseen == 0 {
            0
        } else if local_total >= server_total {
            local_unseen.min(server_unseen)
        } else {
            server_unseen
        };
        (unread, 0)
    }
}

const ATTACHMENT_BATCH_MAX_OCTETS: u64 = 8 * 1024 * 1024;
const ATTACHMENT_BATCH_MAX_SECTIONS: usize = 16;

trait AttachmentFetchClient {
    async fn fetch_body_structure(
        &mut self,
        remote_name: &str,
        uid: u32,
    ) -> Result<Option<Vec<BodyPart>>>;
    async fn fetch_section(
        &mut self,
        remote_name: &str,
        uid: u32,
        section: &str,
    ) -> Result<Vec<u8>>;
    async fn fetch_sections(
        &mut self,
        remote_name: &str,
        uid: u32,
        sections: &[&str],
    ) -> Result<HashMap<String, Result<Vec<u8>>>>;
    async fn fetch_raw(&mut self, remote_name: &str, uid: u32) -> Result<Vec<u8>>;
}

impl AttachmentFetchClient for Worker {
    async fn fetch_body_structure(
        &mut self,
        remote_name: &str,
        uid: u32,
    ) -> Result<Option<Vec<BodyPart>>> {
        if let Some(position) = self
            .bodystructure_cache
            .iter()
            .position(|((mailbox, cached_uid), _)| mailbox == remote_name && *cached_uid == uid)
            && let Some((key, parts)) = self.bodystructure_cache.remove(position)
        {
            let cloned = parts.clone();
            self.bodystructure_cache.push_back((key, parts));
            return Ok(Some(cloned));
        }
        let fetched = self
            .with_imap(Some(remote_name), async |connection| {
                connection.fetch_body_structure(uid).await
            })
            .await?;
        if let Some(parts) = fetched {
            if self.bodystructure_cache.len() >= MAX_CACHED_BODYSTRUCTURES {
                self.bodystructure_cache.pop_front();
            }
            self.bodystructure_cache
                .push_back(((remote_name.to_owned(), uid), parts.clone()));
            return Ok(Some(parts));
        }
        Ok(None)
    }

    async fn fetch_section(
        &mut self,
        remote_name: &str,
        uid: u32,
        section: &str,
    ) -> Result<Vec<u8>> {
        self.with_imap(Some(remote_name), async |connection| {
            connection.fetch_section(uid, section).await
        })
        .await
    }

    async fn fetch_sections(
        &mut self,
        remote_name: &str,
        uid: u32,
        sections: &[&str],
    ) -> Result<HashMap<String, Result<Vec<u8>>>> {
        self.with_imap(Some(remote_name), async |connection| {
            connection.fetch_sections(uid, sections).await
        })
        .await
    }

    async fn fetch_raw(&mut self, remote_name: &str, uid: u32) -> Result<Vec<u8>> {
        self.with_imap(Some(remote_name), async |connection| {
            connection.fetch_raw(uid).await
        })
        .await
    }
}

fn is_tnef_mime_type(mime_type: &str) -> bool {
    mime_type.eq_ignore_ascii_case("application/ms-tnef")
        || mime_type.eq_ignore_ascii_case("application/vnd.ms-tnef")
}

fn is_tnef_filename(filename: &str) -> bool {
    let lower = filename.trim().to_ascii_lowercase();
    lower == "winmail.dat" || lower.ends_with(".tnef")
}

fn looks_encoded_header_value(value: &str) -> bool {
    value.contains("=?") || value.contains("''")
}

fn normalized_part_mime_type(part: &BodyPart, filename: Option<&str>) -> String {
    let declared = part.mime_type.to_ascii_lowercase();
    if declared == "application/octet-stream"
        && filename.is_some_and(|name| name.to_ascii_lowercase().ends_with(".eml"))
    {
        return "message/rfc822".to_owned();
    }
    declared
}

fn resolve_attachment_part<'a>(
    parts: &'a [BodyPart],
    index: u32,
    cached: Option<&Attachment>,
) -> Option<(&'a BodyPart, String)> {
    if parts.iter().any(|part| {
        is_tnef_mime_type(&part.mime_type) || part.filename.as_deref().is_some_and(is_tnef_filename)
    }) {
        return None;
    }
    let part = parts
        .iter()
        .filter(|part| part.is_attachment)
        .nth(index as usize)?;

    if let Some(cached) = cached {
        let part_mime = normalized_part_mime_type(part, Some(&cached.filename));
        if !part_mime.eq_ignore_ascii_case(&cached.mime_type) {
            return None;
        }
        if let Some(raw_name) = part.filename.as_deref()
            && !looks_encoded_header_value(raw_name)
            && raw_name != cached.filename
        {
            return None;
        }
        return Some((part, cached.filename.clone()));
    }

    let filename = match part.filename.as_deref() {
        Some(raw_name) if !looks_encoded_header_value(raw_name) => raw_name.to_owned(),
        Some(_) => return None,
        None if part.mime_type.eq_ignore_ascii_case("message/rfc822") => return None,
        None if part.mime_type.eq_ignore_ascii_case("text/calendar") => "invite.ics".to_owned(),
        None => format!("attachment-{}", index + 1),
    };
    Some((part, filename))
}

fn decoded_size_matches(
    decoded_len: u64,
    cached_size: u64,
    part_octets: u32,
    transfer_encoding: &str,
) -> bool {
    if decoded_len == cached_size {
        return true;
    }
    let estimated = mail_mime::estimate_decoded_size(part_octets, transfer_encoding);
    if cached_size == estimated {
        let enc = transfer_encoding.trim();
        if enc.eq_ignore_ascii_case("base64") || enc.eq_ignore_ascii_case("quoted-printable") {
            return decoded_len <= estimated;
        }
    }
    false
}

async fn save_attachment_with<C: AttachmentFetchClient>(
    client: &mut C,
    store: &Arc<Store>,
    email_id: i64,
    index: u32,
    directory: &std::path::Path,
) -> Result<String> {
    let subdir = format!("{email_id}-{index}");
    let lookup_dir = directory.to_path_buf();
    let lookup_subdir = subdir.clone();
    let cached = run_blocking(move || {
        Ok(crate::find_cached_contained_file(
            &lookup_dir,
            &lookup_subdir,
        ))
    })
    .await?;
    if let Some(cached) = cached {
        return Ok(cached);
    }
    let store_for_lookup = store.clone();
    let (remote_name, uid, cached_attachment) = run_blocking(move || {
        let (remote_name, uid) = store_for_lookup.fetch_location(email_id)?;
        let cached_attachment = store_for_lookup.body_attachment(email_id, index)?;
        Ok((remote_name, uid, cached_attachment))
    })
    .await?;

    let is_cached_tnef = cached_attachment
        .as_ref()
        .is_some_and(|att| is_tnef_mime_type(&att.mime_type) || is_tnef_filename(&att.filename));

    if !is_cached_tnef {
        match client.fetch_body_structure(&remote_name, uid).await {
            Ok(Some(parts)) => {
                if let Some((part, filename)) =
                    resolve_attachment_part(&parts, index, cached_attachment.as_ref())
                {
                    match client.fetch_section(&remote_name, uid, &part.section).await {
                        Ok(raw_section) => {
                            let encoding = part.transfer_encoding.clone();
                            let part_octets = part.octets;
                            let cached_size = cached_attachment.as_ref().map(|att| att.size);
                            let section_dir = directory.to_path_buf();
                            let section_subdir = subdir.clone();
                            let saved = run_blocking(move || {
                                let Ok(decoded) =
                                    mail_mime::decode_transfer_encoding(&raw_section, &encoding)
                                else {
                                    return Ok(None);
                                };
                                if cached_size.is_some_and(|size| {
                                    !decoded_size_matches(
                                        decoded.len() as u64,
                                        size,
                                        part_octets,
                                        &encoding,
                                    )
                                }) {
                                    return Ok(None);
                                }
                                crate::write_contained_file(
                                    &section_dir,
                                    &section_subdir,
                                    &filename,
                                    &decoded,
                                )
                                .map(Some)
                            })
                            .await?;
                            if let Some(saved) = saved {
                                return Ok(saved);
                            }
                        }
                        Err(error @ (Error::Auth | Error::Network(_))) => return Err(error),
                        Err(Error::Server(message)) if message.contains("maximum size") => {
                            return Err(Error::Server(message));
                        }
                        Err(_) => {}
                    }
                }
            }
            Err(Error::Network(ref message)) if message.contains("during parsing") => {}
            Err(error @ (Error::Auth | Error::Network(_))) => return Err(error),
            Ok(None) | Err(_) => {}
        }
    }

    let raw = client.fetch_raw(&remote_name, uid).await?;
    let fallback_dir = directory.to_path_buf();
    run_blocking(move || {
        let (filename, bytes) = mail_mime::attachment(&raw, index).ok_or(Error::NotFound)?;
        crate::write_contained_file(&fallback_dir, &subdir, &filename, &bytes)
    })
    .await
}

struct FetchedSectionToDecode {
    index: u32,
    filename: String,
    raw_section: Vec<u8>,
    encoding: String,
    part_octets: u32,
    cached_size: Option<u64>,
}

struct ResolvedAttachment<'a> {
    index: u32,
    part: &'a BodyPart,
    filename: String,
    cached_size: Option<u64>,
}

fn chunk_resolved_attachments<'a>(
    resolved: Vec<ResolvedAttachment<'a>>,
    max_octets: u64,
    max_sections: usize,
) -> Vec<Vec<ResolvedAttachment<'a>>> {
    let max_sections = max_sections.max(1);
    let mut batches = Vec::new();
    let mut current_batch = Vec::new();
    let mut current_octets = 0u64;
    for item in resolved {
        let octets = u64::from(item.part.octets);
        if !current_batch.is_empty()
            && (current_batch.len() >= max_sections
                || current_octets.saturating_add(octets) > max_octets)
        {
            batches.push(std::mem::take(&mut current_batch));
            current_octets = 0;
        }
        current_octets = current_octets.saturating_add(octets);
        current_batch.push(item);
    }
    if !current_batch.is_empty() {
        batches.push(current_batch);
    }
    batches
}

#[cfg(test)]
async fn save_attachments_with<C: AttachmentFetchClient>(
    client: &mut C,
    store: &Arc<Store>,
    email_id: i64,
    indices: &[u32],
    directory: &std::path::Path,
) -> Result<Vec<Result<String>>> {
    save_attachments_with_cache_mode(client, store, email_id, indices, directory, true).await
}

async fn save_attachments_with_cache_mode<C: AttachmentFetchClient>(
    client: &mut C,
    store: &Arc<Store>,
    email_id: i64,
    indices: &[u32],
    directory: &std::path::Path,
    check_cache: bool,
) -> Result<Vec<Result<String>>> {
    if indices.is_empty() {
        return Ok(Vec::new());
    }
    let mut seen = HashSet::with_capacity(indices.len());
    let mut unique_indices = Vec::with_capacity(indices.len());
    for &index in indices {
        if seen.insert(index) {
            unique_indices.push(index);
        }
    }

    let (mut results_by_index, uncached) = if check_cache {
        let lookup_dir = directory.to_path_buf();
        let unique_for_cache = unique_indices.clone();
        run_blocking(move || {
            let mut results_by_index: HashMap<u32, Result<String>> = HashMap::new();
            let mut uncached = Vec::new();
            for index in unique_for_cache {
                let subdir = format!("{email_id}-{index}");
                if let Some(cached) = crate::find_cached_contained_file(&lookup_dir, &subdir) {
                    results_by_index.insert(index, Ok(cached));
                } else {
                    uncached.push(index);
                }
            }
            Ok((results_by_index, uncached))
        })
        .await?
    } else {
        (HashMap::new(), unique_indices)
    };

    if uncached.is_empty() {
        return Ok(indices
            .iter()
            .map(|index| {
                results_by_index
                    .get(index)
                    .cloned()
                    .unwrap_or(Err(Error::NotFound))
            })
            .collect());
    }

    let store_for_lookup = store.clone();
    let (remote_name, uid, cached_attachments) = run_blocking(move || {
        let (remote_name, uid) = store_for_lookup.fetch_location(email_id)?;
        let cached_attachments: HashMap<u32, Attachment> = store_for_lookup
            .body(email_id)?
            .map(|body| {
                body.attachments
                    .into_iter()
                    .map(|att| (att.index, att))
                    .collect()
            })
            .unwrap_or_default();
        Ok((remote_name, uid, cached_attachments))
    })
    .await?;

    let any_cached_tnef = uncached.iter().any(|index| {
        cached_attachments
            .get(index)
            .is_some_and(|att| is_tnef_mime_type(&att.mime_type) || is_tnef_filename(&att.filename))
    });

    let body_structure = if any_cached_tnef {
        None
    } else {
        match client.fetch_body_structure(&remote_name, uid).await {
            Ok(Some(parts)) => Some(parts),
            Err(Error::Network(ref message)) if message.contains("during parsing") => None,
            Err(error @ (Error::Auth | Error::Network(_))) => return Err(error),
            Ok(None) | Err(_) => None,
        }
    };

    let mut needs_raw = Vec::new();
    if let Some(parts) = body_structure {
        let mut resolved = Vec::with_capacity(uncached.len());
        for &index in &uncached {
            let cached = cached_attachments.get(&index);
            if let Some((part, filename)) = resolve_attachment_part(&parts, index, cached) {
                resolved.push(ResolvedAttachment {
                    index,
                    part,
                    filename,
                    cached_size: cached.map(|att| att.size),
                });
            } else {
                needs_raw.push(index);
            }
        }

        let batches = chunk_resolved_attachments(
            resolved,
            ATTACHMENT_BATCH_MAX_OCTETS,
            ATTACHMENT_BATCH_MAX_SECTIONS,
        );
        for batch in batches {
            let section_refs: Vec<&str> = batch
                .iter()
                .map(|item| item.part.section.as_str())
                .collect();
            let mut to_decode: Vec<FetchedSectionToDecode> = Vec::with_capacity(batch.len());
            let mut retry_single: Vec<ResolvedAttachment<'_>> = Vec::new();
            let batch_len = batch.len();

            match client
                .fetch_sections(&remote_name, uid, &section_refs)
                .await
            {
                Ok(mut fetched) => {
                    for item in batch {
                        match fetched.remove(&item.part.section) {
                            Some(Ok(raw_section)) => {
                                to_decode.push(FetchedSectionToDecode {
                                    index: item.index,
                                    filename: item.filename,
                                    raw_section,
                                    encoding: item.part.transfer_encoding.clone(),
                                    part_octets: item.part.octets,
                                    cached_size: item.cached_size,
                                });
                            }
                            Some(Err(error @ (Error::Auth | Error::Network(_)))) => {
                                return Err(error);
                            }
                            Some(Err(Error::Server(message)))
                                if message.contains("maximum size") =>
                            {
                                results_by_index.insert(item.index, Err(Error::Server(message)));
                            }
                            Some(Err(_)) | None => {
                                if batch_len > 1 {
                                    retry_single.push(item);
                                } else {
                                    needs_raw.push(item.index);
                                }
                            }
                        }
                    }
                }
                Err(Error::Network(ref message)) if message.contains("during parsing") => {
                    retry_single.extend(batch);
                }
                Err(error @ (Error::Auth | Error::Network(_))) => return Err(error),
                Err(_) => {
                    if batch_len > 1 {
                        retry_single.extend(batch);
                    } else {
                        for item in batch {
                            needs_raw.push(item.index);
                        }
                    }
                }
            }

            for item in retry_single {
                match client
                    .fetch_section(&remote_name, uid, &item.part.section)
                    .await
                {
                    Ok(raw_section) => {
                        to_decode.push(FetchedSectionToDecode {
                            index: item.index,
                            filename: item.filename,
                            raw_section,
                            encoding: item.part.transfer_encoding.clone(),
                            part_octets: item.part.octets,
                            cached_size: item.cached_size,
                        });
                    }
                    Err(Error::Network(ref message)) if message.contains("during parsing") => {
                        needs_raw.push(item.index);
                    }
                    Err(error @ (Error::Auth | Error::Network(_))) => return Err(error),
                    Err(Error::Server(message)) if message.contains("maximum size") => {
                        results_by_index.insert(item.index, Err(Error::Server(message)));
                    }
                    Err(_) => {
                        needs_raw.push(item.index);
                    }
                }
            }

            if !to_decode.is_empty() {
                let section_dir = directory.to_path_buf();
                let decoded_results = run_blocking(move || {
                    let mut out = Vec::with_capacity(to_decode.len());
                    for item in to_decode {
                        let Ok(decoded) =
                            mail_mime::decode_transfer_encoding(&item.raw_section, &item.encoding)
                        else {
                            out.push((item.index, None));
                            continue;
                        };
                        if item.cached_size.is_some_and(|size| {
                            !decoded_size_matches(
                                decoded.len() as u64,
                                size,
                                item.part_octets,
                                &item.encoding,
                            )
                        }) {
                            out.push((item.index, None));
                            continue;
                        }
                        let section_subdir = format!("{email_id}-{}", item.index);
                        let outcome = crate::write_contained_file(
                            &section_dir,
                            &section_subdir,
                            &item.filename,
                            &decoded,
                        );
                        out.push((item.index, Some(outcome)));
                    }
                    Ok(out)
                })
                .await?;
                for (index, outcome) in decoded_results {
                    if let Some(res) = outcome {
                        results_by_index.insert(index, res);
                    } else {
                        needs_raw.push(index);
                    }
                }
            }
        }
    } else {
        needs_raw = uncached;
    }

    if !needs_raw.is_empty() {
        match client.fetch_raw(&remote_name, uid).await {
            Ok(raw) => {
                let fallback_dir = directory.to_path_buf();
                let raw_indices = needs_raw;
                let extracted_results = run_blocking(move || {
                    let extracted = mail_mime::attachments(&raw, &raw_indices);
                    let mut out = Vec::with_capacity(raw_indices.len());
                    for (index, item) in raw_indices.into_iter().zip(extracted) {
                        let outcome = match item {
                            Some((filename, bytes)) => crate::write_contained_file(
                                &fallback_dir,
                                &format!("{email_id}-{index}"),
                                &filename,
                                &bytes,
                            ),
                            None => Err(Error::NotFound),
                        };
                        out.push((index, outcome));
                    }
                    Ok(out)
                })
                .await?;
                for (index, outcome) in extracted_results {
                    results_by_index.insert(index, outcome);
                }
            }
            Err(error @ (Error::Auth | Error::Network(_))) => return Err(error),
            Err(error) => {
                for index in needs_raw {
                    results_by_index.insert(index, Err(error.clone()));
                }
            }
        }
    }

    Ok(indices
        .iter()
        .map(|index| {
            results_by_index
                .get(index)
                .cloned()
                .unwrap_or(Err(Error::NotFound))
        })
        .collect())
}

fn defer_selected_target(targets: &mut [Mailbox], selected: &str) {
    if targets.len() <= 1 {
        return;
    }
    if let Some(position) = targets
        .iter()
        .position(|mailbox| mailbox.remote_name == selected)
    {
        targets[position..].rotate_left(1);
    }
}

fn should_reconcile_older_uids(
    force: bool,
    local_count: usize,
    server_total: u32,
    previous_total: u32,
    last_checked_at: Option<i64>,
    now: i64,
) -> bool {
    force
        || local_count > server_total as usize
        || server_total < previous_total
        || last_checked_at.is_some_and(|at| now - at >= OLDER_UID_RECONCILE_INTERVAL_MS)
}

fn should_skip_status(
    state: &MailboxSyncState,
    force: bool,
    known_condstore: Option<bool>,
    now: i64,
) -> bool {
    if state.synced_at.is_none() {
        return true;
    }
    if known_condstore == Some(false) {
        if force {
            return true;
        }
        if state
            .synced_at
            .is_some_and(|at| now - at >= FLAG_RESYNC_INTERVAL_MS)
        {
            return true;
        }
    }
    false
}

fn map_headers_to_uids(headers: Vec<(u32, Vec<u8>)>) -> HashMap<String, Vec<u32>> {
    let mut by_id: HashMap<String, Vec<u32>> = HashMap::new();
    for (uid, header) in headers {
        if let Some(message_id) = mail_mime::parse_summary(&header, &[]).message_id {
            by_id
                .entry(message_id.to_ascii_lowercase())
                .or_default()
                .push(uid);
        }
    }
    by_id
}

trait MessageLocateClient {
    async fn locate_in_mailbox(
        &mut self,
        remote_name: &str,
        message_ids: &[&str],
    ) -> Result<HashMap<String, Vec<u32>>>;

    fn blocking_semaphore(&self) -> Option<Arc<Semaphore>> {
        None
    }
}

impl MessageLocateClient for Worker {
    async fn locate_in_mailbox(
        &mut self,
        remote_name: &str,
        message_ids: &[&str],
    ) -> Result<HashMap<String, Vec<u32>>> {
        if message_ids.is_empty() {
            return Ok(HashMap::new());
        }
        let bg_blocking = self.bg_blocking.clone();
        self.with_imap(Some(remote_name), async |connection| {
            let matched_uids = connection.search_message_ids(message_ids).await?;
            if matched_uids.is_empty() {
                return Ok(HashMap::new());
            }
            if message_ids.len() == 1 {
                return Ok(HashMap::from([(
                    message_ids[0].to_ascii_lowercase(),
                    matched_uids,
                )]));
            }
            let headers = connection.fetch_message_id_headers(&matched_uids).await?;
            run_bg_blocking(&bg_blocking, move || Ok(map_headers_to_uids(headers))).await
        })
        .await
    }

    fn blocking_semaphore(&self) -> Option<Arc<Semaphore>> {
        Some(self.bg_blocking.clone())
    }
}

async fn locate_on_server_with<C: MessageLocateClient>(
    client: &mut C,
    store: &Arc<Store>,
    sources: &[Source],
) -> Result<(Vec<Source>, HashMap<i64, String>)> {
    if sources.is_empty() {
        return Ok((Vec::new(), HashMap::new()));
    }

    let mut unresolved_email_ids = Vec::new();
    let mut seen_email_ids = HashSet::new();
    let mut mailbox_ids = Vec::new();
    let mut seen_mailbox_ids = HashSet::new();
    for source in sources {
        if seen_mailbox_ids.insert(source.mailbox_id) {
            mailbox_ids.push(source.mailbox_id);
        }
        if source.uid.is_none() && seen_email_ids.insert(source.email_id) {
            unresolved_email_ids.push(source.email_id);
        }
    }

    let store_for_lookup = Arc::clone(store);
    let semaphore = client.blocking_semaphore();
    let (message_ids, remote_names) = run_bg_blocking_opt(semaphore, move || {
        let message_ids = if unresolved_email_ids.is_empty() {
            HashMap::new()
        } else {
            store_for_lookup.email_message_ids(&unresolved_email_ids)?
        };
        let remote_names = store_for_lookup.mailbox_remote_names(&mailbox_ids)?;
        Ok((message_ids, remote_names))
    })
    .await?;

    let mut located = Vec::with_capacity(sources.len());
    let mut claimed: HashSet<(i64, u32)> = sources
        .iter()
        .filter_map(|source| source.uid.map(|uid| (source.mailbox_id, uid)))
        .collect();
    let mut missing_by_mailbox: BTreeMap<i64, Vec<(Source, String)>> = BTreeMap::new();
    for source in sources {
        if source.uid.is_some() {
            located.push(*source);
            continue;
        }
        let Some(message_id) = message_ids.get(&source.email_id) else {
            continue;
        };
        missing_by_mailbox
            .entry(source.mailbox_id)
            .or_default()
            .push((*source, message_id.clone()));
    }
    for (mailbox_id, entries) in missing_by_mailbox {
        let remote_name = remote_names.get(&mailbox_id).ok_or(Error::NotFound)?;
        let mut seen = HashSet::with_capacity(entries.len());
        let unique_ids: Vec<&str> = entries
            .iter()
            .filter_map(|(_, message_id)| {
                let key = message_id.to_ascii_lowercase();
                seen.insert(key).then_some(message_id.as_str())
            })
            .collect();
        let found_by_id = client.locate_in_mailbox(remote_name, &unique_ids).await?;
        for (source, message_id) in entries {
            let uids = found_by_id
                .get(&message_id.to_ascii_lowercase())
                .cloned()
                .unwrap_or_default();
            if let Some(uid) = newest_unclaimed(source.mailbox_id, uids, &mut claimed) {
                located.push(Source {
                    uid: Some(uid),
                    ..source
                });
            }
        }
    }
    for source in &located {
        if !remote_names.contains_key(&source.mailbox_id) {
            return Err(Error::NotFound);
        }
    }
    Ok((located, remote_names))
}

trait MailboxSyncClient {
    fn known_condstore(&self) -> Option<bool>;
    async fn status(&mut self, remote_name: &str) -> Result<(MailboxStatus, bool)>;
    async fn select(&mut self, remote_name: &str) -> Result<(MailboxStatus, bool)>;
    async fn internal_date(&mut self, remote_name: &str, sequence: u32) -> Result<Option<i64>>;
    async fn search_since(&mut self, remote_name: &str, since_millis: i64) -> Result<Vec<u32>>;
    async fn search_all(&mut self, remote_name: &str) -> Result<Vec<u32>> {
        self.search_since(remote_name, 0).await
    }
    async fn search_unseen(&mut self, remote_name: &str) -> Result<Vec<u32>>;
    async fn search_messages(
        &mut self,
        remote_name: &str,
        query: &ParsedSearchQuery,
    ) -> Result<Vec<u32>>;
    async fn fetch_summaries(
        &mut self,
        remote_name: &str,
        uids: &[u32],
    ) -> Result<Vec<FetchedSummary>>;
    async fn fetch_flags(
        &mut self,
        remote_name: &str,
        set: &str,
        changed_since: Option<u64>,
    ) -> Result<Vec<FlagUpdate>>;
    async fn fetch_has_attachments(
        &mut self,
        remote_name: &str,
        uids: &[u32],
    ) -> Result<Vec<(u32, bool)>>;
    async fn yield_urgent(&mut self) {}
    fn older_uid_checked_at(&self, _mailbox_id: i64) -> Option<i64> {
        None
    }
    fn record_older_uid_checked(&mut self, _mailbox_id: i64, _at: i64) {}
    async fn yield_urgent_non_search(&mut self) {
        self.yield_urgent().await;
    }
    fn blocking_semaphore(&self) -> Option<Arc<Semaphore>> {
        None
    }
}

impl MailboxSyncClient for Worker {
    fn known_condstore(&self) -> Option<bool> {
        self.connection
            .as_ref()
            .map(|connection| connection.capabilities.condstore)
    }

    async fn status(&mut self, remote_name: &str) -> Result<(MailboxStatus, bool)> {
        self.with_imap(None, async |connection| {
            Ok((
                connection.status(remote_name).await?,
                connection.capabilities.condstore,
            ))
        })
        .await
    }

    async fn select(&mut self, remote_name: &str) -> Result<(MailboxStatus, bool)> {
        self.with_imap(None, async |connection| {
            Ok((
                connection.select(remote_name).await?,
                connection.capabilities.condstore,
            ))
        })
        .await
    }

    async fn internal_date(&mut self, remote_name: &str, sequence: u32) -> Result<Option<i64>> {
        self.with_imap(Some(remote_name), async |connection| {
            connection.internal_date(sequence).await
        })
        .await
    }

    async fn search_since(&mut self, remote_name: &str, since_millis: i64) -> Result<Vec<u32>> {
        self.with_imap(Some(remote_name), async |connection| {
            connection.search_since(since_millis).await
        })
        .await
    }

    async fn search_all(&mut self, remote_name: &str) -> Result<Vec<u32>> {
        self.with_imap(Some(remote_name), async |connection| {
            connection.search_all().await
        })
        .await
    }

    async fn search_unseen(&mut self, remote_name: &str) -> Result<Vec<u32>> {
        self.with_imap(Some(remote_name), async |connection| {
            connection.search_unseen().await
        })
        .await
    }

    async fn search_messages(
        &mut self,
        remote_name: &str,
        query: &ParsedSearchQuery,
    ) -> Result<Vec<u32>> {
        self.with_imap(Some(remote_name), async |connection| {
            connection.search_messages(query).await
        })
        .await
    }

    async fn fetch_summaries(
        &mut self,
        remote_name: &str,
        uids: &[u32],
    ) -> Result<Vec<FetchedSummary>> {
        self.with_imap(Some(remote_name), async |connection| {
            connection.fetch_summaries(uids).await
        })
        .await
    }

    async fn fetch_flags(
        &mut self,
        remote_name: &str,
        set: &str,
        changed_since: Option<u64>,
    ) -> Result<Vec<FlagUpdate>> {
        self.with_imap(Some(remote_name), async |connection| {
            connection.fetch_flags(set, changed_since).await
        })
        .await
    }

    async fn fetch_has_attachments(
        &mut self,
        remote_name: &str,
        uids: &[u32],
    ) -> Result<Vec<(u32, bool)>> {
        self.with_imap(Some(remote_name), async |connection| {
            connection.fetch_has_attachments(uids).await
        })
        .await
    }

    async fn yield_urgent(&mut self) {
        self.serve_urgent().await;
    }

    fn older_uid_checked_at(&self, mailbox_id: i64) -> Option<i64> {
        self.older_uid_checked_at.get(&mailbox_id).copied()
    }

    fn record_older_uid_checked(&mut self, mailbox_id: i64, at: i64) {
        self.older_uid_checked_at.insert(mailbox_id, at);
    }

    async fn yield_urgent_non_search(&mut self) {
        self.serve_urgent_non_search().await;
    }

    fn blocking_semaphore(&self) -> Option<Arc<Semaphore>> {
        Some(self.bg_blocking.clone())
    }
}

struct PendingMailboxSync {
    status: Option<MailboxStatus>,
    selected: MailboxStatus,
    server_unseen: Option<u32>,
    condstore: bool,
    same_validity: bool,
    window_start: Option<i64>,
    state: MailboxSyncState,
    local_uids: HashSet<u32>,
    removed_any: bool,
    older_flag_updates: Vec<(u32, mail_model::Flags)>,
    unfetched_unseen: Option<u32>,
    remaining_uids: Vec<u32>,
}

fn ingest_fetched_summaries(
    store: &Store,
    account_id: &str,
    mailbox_id: i64,
    summaries: Vec<FetchedSummary>,
) -> Result<(Vec<FetchedMessage>, Vec<u32>)> {
    let mut deleted_uids = Vec::new();
    let messages: Vec<FetchedMessage> = summaries
        .into_iter()
        .filter_map(|summary| {
            if summary.flags.deleted {
                deleted_uids.push(summary.uid);
                None
            } else {
                Some(fetched_message(summary))
            }
        })
        .collect();
    if !deleted_uids.is_empty() {
        store.ignore_uids(mailbox_id, &deleted_uids, "deleted")?;
    }
    let rejected_duplicates =
        store.insert_messages_tracking_duplicates(account_id, mailbox_id, &messages)?;
    Ok((messages, rejected_duplicates))
}

async fn fetch_summary_batches_with<C: MailboxSyncClient>(
    client: &mut C,
    store: &Arc<Store>,
    events: &Events,
    account_id: &str,
    mailbox: &Mailbox,
    uids: &[u32],
) -> Result<()> {
    let remote_name = mailbox.remote_name.as_str();
    let semaphore = client.blocking_semaphore();
    for batch in uids.chunks(FETCH_BATCH_SIZE) {
        let summaries = client.fetch_summaries(remote_name, batch).await?;
        let store_for_batch = store.clone();
        let account_id_owned = account_id.to_owned();
        let mailbox_id = mailbox.id;
        let mailbox_role = mailbox.role;
        let (inserted_any, changed_mailboxes) = run_bg_blocking_opt(semaphore.clone(), move || {
            let (messages, rejected_duplicates) = ingest_fetched_summaries(
                &store_for_batch,
                &account_id_owned,
                mailbox_id,
                summaries,
            )?;
            let changed_mailboxes = if mailbox_role == Some(MailboxRole::Inbox) {
                let (routed_junk_id, blocked_uids) = auto_route_blocked_senders(
                    &store_for_batch,
                    &account_id_owned,
                    mailbox_id,
                    &messages,
                    &rejected_duplicates,
                )?;
                let mut changed = Vec::new();
                if let Some(junk_id) = routed_junk_id {
                    changed.push(junk_id);
                }
                let (routed_archive_id, muted_uids) = auto_route_muted_threads(
                    &store_for_batch,
                    &account_id_owned,
                    mailbox_id,
                    &messages,
                    &rejected_duplicates,
                    &blocked_uids,
                )?;
                if let Some(archive_id) = routed_archive_id {
                    changed.push(archive_id);
                }
                let mut excluded_uids = blocked_uids;
                excluded_uids.extend(muted_uids);
                let rule_mailboxes = crate::inbox_rules::apply_inbox_rules_to_new_messages(
                    &store_for_batch,
                    &account_id_owned,
                    mailbox_id,
                    &messages,
                    &rejected_duplicates,
                    &excluded_uids,
                )?;
                changed.extend(rule_mailboxes);
                changed
            } else {
                Vec::new()
            };
            Ok((
                messages.len() > rejected_duplicates.len(),
                changed_mailboxes,
            ))
        })
        .await?;
        if !changed_mailboxes.is_empty() {
            let mut all_changed = Vec::with_capacity(changed_mailboxes.len() + 1);
            all_changed.push(mailbox.id);
            all_changed.extend(changed_mailboxes);
            events.mailboxes_changed(all_changed);
        } else if inserted_any {
            events.mailboxes_changed([mailbox.id]);
        }
        client.yield_urgent().await;
    }
    Ok(())
}

fn auto_route_blocked_senders(
    store: &Store,
    account_id: &str,
    inbox_mailbox_id: i64,
    messages: &[FetchedMessage],
    rejected_duplicates: &[u32],
) -> Result<(Option<i64>, HashSet<u32>)> {
    if messages.is_empty() {
        return Ok((None, HashSet::new()));
    }
    let blocked = store.blocked_sender_set(account_id)?;
    if blocked.is_empty() {
        return Ok((None, HashSet::new()));
    }
    let rejected: HashSet<u32> = rejected_duplicates.iter().copied().collect();
    let blocked_uids: Vec<u32> = messages
        .iter()
        .filter(|message| !rejected.contains(&message.uid))
        .filter(|message| {
            let sender = message
                .headers
                .effective_sender()
                .or_else(|| message.headers.from.first().map(|addr| addr.email.as_str()));
            sender
                .map(normalize_stream_scope_value)
                .is_some_and(|email| blocked.contains(&email))
        })
        .map(|message| message.uid)
        .collect();
    if blocked_uids.is_empty() {
        return Ok((None, HashSet::new()));
    }
    let Some(junk) = store.mailbox_by_role(account_id, MailboxRole::Junk)? else {
        return Ok((None, HashSet::new()));
    };
    if junk.id == inbox_mailbox_id {
        return Ok((None, HashSet::new()));
    }
    let email_ids = store.email_ids_for_uids(inbox_mailbox_id, &blocked_uids)?;
    if email_ids.is_empty() {
        return Ok((None, HashSet::new()));
    }
    let sources = store.move_emails(&email_ids, inbox_mailbox_id, Some(junk.id))?;
    if sources.is_empty() {
        return Ok((None, HashSet::new()));
    }
    operations::enqueue_relocation(store, account_id, sources, Some(junk.id), now_millis())?;
    Ok((Some(junk.id), blocked_uids.into_iter().collect()))
}

pub(crate) fn auto_route_muted_threads(
    store: &Store,
    account_id: &str,
    inbox_mailbox_id: i64,
    messages: &[FetchedMessage],
    rejected_duplicates: &[u32],
    excluded_uids: &HashSet<u32>,
) -> Result<(Option<i64>, HashSet<u32>)> {
    if messages.is_empty() {
        return Ok((None, HashSet::new()));
    }
    let rejected: HashSet<u32> = rejected_duplicates.iter().copied().collect();
    let candidate_messages: HashMap<u32, &FetchedMessage> = messages
        .iter()
        .filter(|message| !rejected.contains(&message.uid) && !excluded_uids.contains(&message.uid))
        .map(|message| (message.uid, message))
        .collect();
    if candidate_messages.is_empty() {
        return Ok((None, HashSet::new()));
    }
    let candidate_uids: Vec<u32> = candidate_messages.keys().copied().collect();
    let muted_rows = store.muted_inbox_emails_for_uids(inbox_mailbox_id, &candidate_uids)?;
    if muted_rows.is_empty() {
        return Ok((None, HashSet::new()));
    }

    let direct_addresses = store.account_direct_addresses(account_id)?;
    let mut unmute_thread_ids: Vec<i64> = Vec::new();
    let mut archive_email_ids: Vec<i64> = Vec::new();
    let mut archived_uids: HashSet<u32> = HashSet::new();

    for (uid, email_id, thread_id) in muted_rows {
        let Some(message) = candidate_messages.get(&uid) else {
            continue;
        };
        let directly_addressed = !direct_addresses.is_empty()
            && message
                .headers
                .to
                .iter()
                .chain(message.headers.cc.iter())
                .any(|addr| direct_addresses.contains(&addr.email.trim().to_ascii_lowercase()));
        if directly_addressed {
            unmute_thread_ids.push(thread_id);
        } else {
            archive_email_ids.push(email_id);
            archived_uids.insert(uid);
        }
    }

    if !unmute_thread_ids.is_empty() {
        store.set_threads_muted(&unmute_thread_ids, false, now_millis())?;
    }

    if archive_email_ids.is_empty() {
        return Ok((None, HashSet::new()));
    }

    let archive_target = store
        .mailbox_by_role(account_id, MailboxRole::Archive)?
        .or(store.mailbox_by_role(account_id, MailboxRole::All)?);
    let Some(archive) = archive_target else {
        // Account has no Archive or All Mail folder: keep muted locally, suppress notifications,
        // and hide from default Inbox filter without deleting messages.
        return Ok((None, archived_uids));
    };
    if archive.id == inbox_mailbox_id {
        return Ok((None, archived_uids));
    }

    let sources = store.move_emails(&archive_email_ids, inbox_mailbox_id, Some(archive.id))?;
    if sources.is_empty() {
        return Ok((None, HashSet::new()));
    }
    operations::enqueue_relocation(store, account_id, sources, Some(archive.id), now_millis())?;
    Ok((Some(archive.id), archived_uids))
}

fn select_remote_search_mailboxes(
    account_mailboxes: &[Mailbox],
    scoped_mailbox_ids: &[i64],
    synced_mailbox_ids: &HashSet<i64>,
) -> Vec<Mailbox> {
    let is_searchable = |mailbox: &Mailbox| {
        mailbox.selectable
            && !(mailbox.total_count == 0 && synced_mailbox_ids.contains(&mailbox.id))
    };
    if !scoped_mailbox_ids.is_empty() {
        let scope: HashSet<i64> = scoped_mailbox_ids.iter().copied().collect();
        return account_mailboxes
            .iter()
            .filter(|mailbox| scope.contains(&mailbox.id) && is_searchable(mailbox))
            .cloned()
            .collect();
    }
    if let Some(all_mail) = account_mailboxes
        .iter()
        .find(|mailbox| mailbox.role == Some(MailboxRole::All) && mailbox.selectable)
    {
        return if is_searchable(all_mail) {
            vec![all_mail.clone()]
        } else {
            Vec::new()
        };
    }
    let mut targets: Vec<Mailbox> = account_mailboxes
        .iter()
        .filter(|mailbox| {
            is_searchable(mailbox)
                && !matches!(
                    mailbox.role,
                    Some(MailboxRole::Trash | MailboxRole::Junk | MailboxRole::Flagged)
                )
        })
        .cloned()
        .collect();
    targets.sort_by_key(|mailbox| match mailbox.role {
        Some(MailboxRole::Inbox) => 0,
        Some(MailboxRole::Sent) => 1,
        Some(MailboxRole::Archive) => 2,
        Some(MailboxRole::Drafts) => 3,
        _ => 4,
    });
    targets
}

#[allow(clippy::too_many_arguments)]
async fn search_remote_mailboxes_with<C: MailboxSyncClient>(
    client: &mut C,
    store: &Arc<Store>,
    events: &Events,
    account_id: &str,
    mailboxes: &[Mailbox],
    query: &ParsedSearchQuery,
    max_total: usize,
    is_cancelled: impl Fn() -> bool,
) -> Result<u32> {
    if max_total == 0 {
        return Ok(0);
    }
    let mut total_fetched: usize = 0;
    let mut total_inserted: u32 = 0;
    let mut first_error: Option<Error> = None;
    let mut any_succeeded = false;

    for (mailbox_index, mailbox) in mailboxes.iter().enumerate() {
        if is_cancelled() {
            return Ok(total_inserted);
        }
        let remaining = max_total.saturating_sub(total_fetched);
        if remaining == 0 {
            break;
        }
        let mut matched_uids = match client.search_messages(&mailbox.remote_name, query).await {
            Ok(uids) => {
                any_succeeded = true;
                uids
            }
            Err(error) => {
                if first_error.is_none() {
                    first_error = Some(error);
                }
                if is_cancelled() {
                    return Ok(total_inserted);
                }
                if mailbox_index + 1 < mailboxes.len() {
                    client.yield_urgent_non_search().await;
                }
                continue;
            }
        };
        if matched_uids.is_empty() {
            if is_cancelled() {
                return Ok(total_inserted);
            }
            if mailbox_index + 1 < mailboxes.len() {
                client.yield_urgent_non_search().await;
            }
            continue;
        }
        matched_uids.sort_unstable_by(|a, b| b.cmp(a));
        let mailbox_id = mailbox.id;
        let store_for_uids = store.clone();
        let local: HashSet<u32> =
            run_blocking(move || Ok(store_for_uids.local_uids(mailbox_id)?.into_iter().collect()))
                .await?;
        let to_fetch: Vec<u32> = matched_uids
            .into_iter()
            .filter(|uid| !local.contains(uid))
            .take(remaining)
            .collect();
        if to_fetch.is_empty() {
            if is_cancelled() {
                return Ok(total_inserted);
            }
            if mailbox_index + 1 < mailboxes.len() {
                client.yield_urgent_non_search().await;
            }
            continue;
        }
        let remote_name = mailbox.remote_name.as_str();
        for batch in to_fetch.chunks(FETCH_BATCH_SIZE) {
            if is_cancelled() {
                return Ok(total_inserted);
            }
            let summaries = client.fetch_summaries(remote_name, batch).await?;
            total_fetched = total_fetched.saturating_add(batch.len());
            let store_for_batch = store.clone();
            let account_id_owned = account_id.to_owned();
            let inserted = run_blocking(move || {
                let (messages, rejected_duplicates) = ingest_fetched_summaries(
                    &store_for_batch,
                    &account_id_owned,
                    mailbox_id,
                    summaries,
                )?;
                Ok(messages.len().saturating_sub(rejected_duplicates.len()))
            })
            .await?;
            if inserted > 0 {
                total_inserted = total_inserted.saturating_add(inserted as u32);
                events.mailboxes_changed([mailbox_id]);
            }
            client.yield_urgent_non_search().await;
        }
    }

    if !any_succeeded && let Some(error) = first_error {
        return Err(error);
    }
    Ok(total_inserted)
}

#[cfg(test)]
async fn sync_mailbox_with<C: MailboxSyncClient>(
    client: &mut C,
    store: &Arc<Store>,
    events: &Events,
    account_id: &str,
    mailbox: &Mailbox,
    force: bool,
    page: Option<usize>,
) -> Result<bool> {
    Ok(
        sync_mailbox_step_with(client, store, events, account_id, mailbox, force, page)
            .await?
            .is_none(),
    )
}

async fn sync_mailbox_step_with<C: MailboxSyncClient>(
    client: &mut C,
    store: &Arc<Store>,
    events: &Events,
    account_id: &str,
    mailbox: &Mailbox,
    force: bool,
    page: Option<usize>,
) -> Result<Option<PendingMailboxSync>> {
    let remote_name = mailbox.remote_name.as_str();
    let semaphore = client.blocking_semaphore();
    let known_condstore = client.known_condstore();
    let now = now_millis();
    let mailbox_id = mailbox.id;
    let mailbox_role = mailbox.role;
    let store_for_state = store.clone();
    let account_id_for_state = account_id.to_owned();
    let (state, previous_total, mut window_start, skip_status) =
        run_bg_blocking_opt(semaphore.clone(), move || {
            let state = store_for_state.mailbox_sync_state(mailbox_id)?;
            let previous_total = store_for_state.mailbox(mailbox_id)?.total_count;
            let sync_window_days = store_for_state
                .account_sync_window_days(&account_id_for_state)
                .unwrap_or(mail_model::DEFAULT_SYNC_WINDOW_DAYS);
            let window_start = if sync_window_days == 0 {
                None
            } else {
                let window_ms = i64::from(sync_window_days) * ONE_DAY_MS;
                Some(state.sync_since.unwrap_or_else(|| now_millis() - window_ms))
            };
            let skip = should_skip_status(&state, force, known_condstore, now);
            Ok((state, previous_total, window_start, skip))
        })
        .await?;
    let status = if skip_status {
        None
    } else {
        let (status, condstore) = client.status(remote_name).await?;
        let store_for_check = store.clone();
        let state_for_check = state.clone();
        let (unchanged, counts_changed) = run_bg_blocking_opt(semaphore.clone(), move || {
            let flags_unchanged = match (condstore, status.highest_modseq) {
                (true, Some(modseq)) => state_for_check.highest_modseq == Some(modseq),
                _ => {
                    !force
                        && state_for_check
                            .synced_at
                            .is_some_and(|at| now_millis() - at < FLAG_RESYNC_INTERVAL_MS)
                }
            };
            let local_count = store_for_check.local_uid_count(mailbox_id)?;
            let unchanged = state_for_check.synced_at.is_some()
                && status.uid_next.is_some()
                && state_for_check.uidvalidity == status.uid_validity
                && state_for_check.uidnext == status.uid_next
                && flags_unchanged
                && local_count <= status.messages
                && (status.messages == 0 || local_count > 0);
            if unchanged {
                let changed =
                    store_for_check.set_mailbox_total_count(mailbox_id, status.messages)?;
                return Ok((true, changed));
            }
            let defer_inbox_unread = mailbox_role == Some(MailboxRole::Inbox)
                && (state.synced_at.is_some() || local_count > 0);
            let counts_changed = if defer_inbox_unread {
                store_for_check.set_mailbox_total_count(mailbox_id, status.messages)?
            } else {
                store_for_check.set_mailbox_counts(mailbox_id, status.messages, status.unseen)?
            };
            Ok((false, counts_changed))
        })
        .await?;
        if counts_changed {
            events.mailboxes_changed([mailbox.id]);
        }
        if unchanged {
            return Ok(None);
        }
        Some(status)
    };

    let (selected, condstore) = client.select(remote_name).await?;
    if status.is_none() {
        let selected_messages = selected.messages;
        let store_for_count = store.clone();
        let changed = run_bg_blocking_opt(semaphore.clone(), move || {
            store_for_count.set_mailbox_total_count(mailbox_id, selected_messages)
        })
        .await?;
        if changed {
            events.mailboxes_changed([mailbox.id]);
        }
    }
    let server_total = status.map_or(selected.messages, |s| s.messages);
    let mut server_unseen = status.map(|s| s.unseen);
    let same_validity = state.uidvalidity.is_some() && state.uidvalidity == selected.uid_validity;
    let store_for_uids = store.clone();
    let account_id_owned = account_id.to_owned();
    let reset_needed = state.uidvalidity.is_some() && !same_validity;
    let selected_uid_validity = selected.uid_validity;
    let (mut local_uids, mut ignored_uids): (HashSet<u32>, HashSet<u32>) =
        run_bg_blocking_opt(semaphore.clone(), move || {
            if reset_needed {
                reset_mailbox_uidvalidity(
                    &store_for_uids,
                    &account_id_owned,
                    mailbox_id,
                    selected_uid_validity,
                )?;
            }
            let local_uids = store_for_uids.local_uids(mailbox_id)?.into_iter().collect();
            let ignored_uids = store_for_uids
                .ignored_uids(mailbox_id)?
                .into_iter()
                .collect();
            Ok((local_uids, ignored_uids))
        })
        .await?;
    if let Some(start) = window_start
        && local_uids.is_empty()
        && selected.messages > 0
    {
        let first_of_page = selected
            .messages
            .saturating_sub(FETCH_BATCH_SIZE as u32 - 1)
            .max(1);
        if let Some(date) = client.internal_date(remote_name, first_of_page).await? {
            window_start = Some(start.min(date - ONE_DAY_MS));
        }
    }
    let server_uids: HashSet<u32> = match window_start {
        Some(start) => client.search_since(remote_name, start).await?,
        None => client.search_all(remote_name).await?,
    }
    .into_iter()
    .collect();
    let min_since_uid = server_uids.iter().copied().min();
    let mut removed: Vec<u32> = match min_since_uid {
        Some(min_uid) => local_uids
            .difference(&server_uids)
            .copied()
            .filter(|uid| *uid >= min_uid)
            .collect(),
        None if server_total == 0 => local_uids.iter().copied().collect(),
        None => Vec::new(),
    };
    let changed_since = state.highest_modseq.filter(|_| condstore && same_validity);
    let mut older_flag_updates = Vec::new();
    if changed_since.is_some() {
        let mut older_local_uids: Vec<u32> = match min_since_uid {
            Some(min_uid) => local_uids
                .iter()
                .copied()
                .filter(|uid| *uid < min_uid)
                .collect(),
            None if server_total > 0 => local_uids.iter().copied().collect(),
            None => Vec::new(),
        };
        if older_local_uids.is_empty() {
            client.record_older_uid_checked(mailbox_id, now);
        } else {
            let last_older_check = client.older_uid_checked_at(mailbox_id).or(state.synced_at);
            if should_reconcile_older_uids(
                force,
                local_uids.len(),
                server_total,
                previous_total,
                last_older_check,
                now,
            ) {
                older_local_uids.sort_unstable();
                for chunk in older_local_uids.chunks(UID_CHECK_BATCH_SIZE) {
                    let set = uid_set(chunk);
                    let checked = client.fetch_flags(remote_name, &set, None).await?;
                    let mut alive = HashSet::with_capacity(checked.len());
                    for update in checked {
                        if !update.flags.deleted {
                            alive.insert(update.uid);
                            older_flag_updates.push((update.uid, update.flags));
                        }
                    }
                    for &uid in chunk {
                        if !alive.contains(&uid) {
                            removed.push(uid);
                        }
                    }
                    client.yield_urgent().await;
                }
                client.record_older_uid_checked(mailbox_id, now);
            } else if client.older_uid_checked_at(mailbox_id).is_none()
                && let Some(at) = state.synced_at
            {
                client.record_older_uid_checked(mailbox_id, at);
            }
        }
    }
    let removed_any = !removed.is_empty();
    let store_for_reconcile = store.clone();
    let account_id_owned = account_id.to_owned();
    let server_uids_for_prune = server_uids.clone();
    let (local_uids, ignored_uids, held) = run_bg_blocking_opt(semaphore.clone(), move || {
        if !removed.is_empty() {
            store_for_reconcile.remove_uids(mailbox_id, &removed)?;
            for uid in &removed {
                local_uids.remove(uid);
            }
            ignored_uids = store_for_reconcile
                .ignored_uids(mailbox_id)?
                .into_iter()
                .collect();
        }
        if let Some(min_uid) = min_since_uid {
            let stale_ignored: Vec<u32> = ignored_uids
                .iter()
                .copied()
                .filter(|uid| *uid >= min_uid && !server_uids_for_prune.contains(uid))
                .collect();
            if !stale_ignored.is_empty() {
                store_for_reconcile.prune_ignored_uids(mailbox_id, &stale_ignored)?;
                for uid in &stale_ignored {
                    ignored_uids.remove(uid);
                }
            }
        }
        let held = operations::held_uids(
            &store_for_reconcile,
            &account_id_owned,
            mailbox_id,
            selected_uid_validity,
        )?;
        Ok((local_uids, ignored_uids, held))
    })
    .await?;
    let mut new_uids: Vec<u32> = server_uids
        .difference(&local_uids)
        .filter(|uid| !held.contains(uid) && !ignored_uids.contains(uid))
        .copied()
        .collect();
    new_uids.sort_unstable_by(|left, right| right.cmp(left));
    let mut unfetched_unseen: Option<u32> = None;
    if mailbox.role == Some(MailboxRole::Inbox) {
        if server_unseen == Some(0) || (server_unseen.is_none() && selected.messages == 0) {
            server_unseen = Some(0);
            unfetched_unseen = Some(0);
        } else {
            match client.search_unseen(remote_name).await {
                Ok(unseen_uids) => {
                    if server_unseen.is_none() {
                        server_unseen = Some(unseen_uids.len() as u32);
                    }
                    let existing: HashSet<u32> = new_uids.iter().copied().collect();
                    let mut extra_unseen: Vec<u32> = unseen_uids
                        .into_iter()
                        .filter(|uid| {
                            !local_uids.contains(uid)
                                && !held.contains(uid)
                                && !existing.contains(uid)
                                && !ignored_uids.contains(uid)
                        })
                        .collect();
                    extra_unseen.sort_unstable_by(|left, right| right.cmp(left));
                    let truncated_extra = extra_unseen.len().saturating_sub(FETCH_BATCH_SIZE);
                    extra_unseen.truncate(FETCH_BATCH_SIZE);
                    if !extra_unseen.is_empty() {
                        let mut prioritized = extra_unseen;
                        prioritized.extend(new_uids);
                        new_uids = prioritized;
                    }
                    unfetched_unseen = Some(truncated_extra as u32);
                }
                Err(error) => {
                    eprintln!(
                        "[mail-sync] search_unseen failed for mailbox {} ({}): {}",
                        mailbox.id, remote_name, error
                    );
                    if server_unseen.is_none()
                        && let Ok((fallback, _)) = client.status(remote_name).await
                    {
                        server_unseen = Some(fallback.unseen);
                    }
                }
            }
        }
    }
    let remaining_uids = match page {
        Some(limit) if new_uids.len() > limit => new_uids.split_off(limit),
        _ => Vec::new(),
    };
    fetch_summary_batches_with(client, store, events, account_id, mailbox, &new_uids).await?;
    let pending = PendingMailboxSync {
        status,
        selected,
        server_unseen,
        condstore,
        same_validity,
        window_start,
        state,
        local_uids,
        removed_any,
        older_flag_updates,
        unfetched_unseen,
        remaining_uids,
    };
    if !pending.remaining_uids.is_empty() {
        return Ok(Some(pending));
    }
    finish_mailbox_sync_with(client, store, events, account_id, mailbox, pending).await?;
    Ok(None)
}

async fn finish_mailbox_sync_with<C: MailboxSyncClient>(
    client: &mut C,
    store: &Arc<Store>,
    events: &Events,
    account_id: &str,
    mailbox: &Mailbox,
    pending: PendingMailboxSync,
) -> Result<()> {
    let remote_name = mailbox.remote_name.as_str();
    let semaphore = client.blocking_semaphore();
    let PendingMailboxSync {
        status,
        selected,
        server_unseen,
        condstore,
        same_validity,
        window_start,
        state,
        local_uids,
        removed_any,
        older_flag_updates,
        unfetched_unseen,
        remaining_uids,
    } = pending;
    if !remaining_uids.is_empty() {
        fetch_summary_batches_with(client, store, events, account_id, mailbox, &remaining_uids)
            .await?;
    }

    let changed_since = state.highest_modseq.filter(|_| condstore && same_validity);
    let mut updates = older_flag_updates;
    let mut removed_from_flags = Vec::new();
    match changed_since {
        Some(modseq) => {
            let flag_updates = client.fetch_flags(remote_name, "1:*", Some(modseq)).await?;
            for update in flag_updates {
                if update.flags.deleted {
                    if local_uids.contains(&update.uid) {
                        removed_from_flags.push(update.uid);
                    }
                } else {
                    updates.push((update.uid, update.flags));
                }
            }
        }
        None => {
            let mut uids_to_check: Vec<u32> = local_uids.iter().copied().collect();
            uids_to_check.sort_unstable();
            for chunk in uids_to_check.chunks(UID_CHECK_BATCH_SIZE) {
                let set = uid_set(chunk);
                let checked = client.fetch_flags(remote_name, &set, None).await?;
                let mut alive = HashSet::with_capacity(checked.len());
                for update in checked {
                    if !update.flags.deleted {
                        alive.insert(update.uid);
                        updates.push((update.uid, update.flags));
                    }
                }
                for &uid in chunk {
                    if !alive.contains(&uid) {
                        removed_from_flags.push(uid);
                    }
                }
                client.yield_urgent().await;
            }
            client.record_older_uid_checked(mailbox.id, now_millis());
        }
    }
    let mut changed = removed_any;
    let mailbox_id = mailbox.id;
    if !removed_from_flags.is_empty() {
        let store_for_remove = store.clone();
        run_bg_blocking_opt(semaphore.clone(), move || {
            store_for_remove.remove_uids(mailbox_id, &removed_from_flags)
        })
        .await?;
        changed = true;
    }
    let store_for_unverified = store.clone();
    let unverified = run_bg_blocking_opt(semaphore.clone(), move || {
        store_for_unverified.unverified_attachment_uids(mailbox_id)
    })
    .await?;
    for batch in unverified.chunks(100) {
        let attachment_updates = match client.fetch_has_attachments(remote_name, batch).await {
            Ok(updates) => updates,
            Err(Error::Network(ref message) | Error::Server(ref message))
                if message.contains("during parsing") =>
            {
                break;
            }
            Err(error) => return Err(error),
        };
        let store_for_attach = store.clone();
        changed |= run_bg_blocking_opt(semaphore.clone(), move || {
            store_for_attach.set_attachment_flags(mailbox_id, &attachment_updates)
        })
        .await?;
        client.yield_urgent().await;
    }
    let mailbox_role = mailbox.role;
    let server_total = status.map_or(selected.messages, |s| s.messages);
    let store_for_pre = store.clone();
    let account_id_pre = account_id.to_owned();
    let (local_changes_pending, local_unseen, local_total) =
        run_bg_blocking_opt(semaphore.clone(), move || {
            let local_changes_pending = store_for_pre.has_pending_operations(&account_id_pre)?;
            let local_unseen = store_for_pre.local_unread_count(mailbox_id)?;
            let local_total = store_for_pre.local_uid_count(mailbox_id)?;
            Ok((local_changes_pending, local_unseen, local_total))
        })
        .await?;
    let resolved_unseen = match server_unseen {
        Some(unseen) => unseen,
        None if mailbox_role != Some(MailboxRole::Inbox) && local_total < server_total => {
            match client.search_unseen(remote_name).await {
                Ok(unseen_uids) => unseen_uids.len() as u32,
                Err(_) => local_unseen,
            }
        }
        None => local_unseen,
    };
    let store_for_finish = store.clone();
    let is_inbox = mailbox_role == Some(MailboxRole::Inbox);
    let final_changed = run_bg_blocking_opt(semaphore, move || {
        let mut changed = changed;
        if !local_changes_pending {
            changed |= store_for_finish.update_flags_with_pinned(
                mailbox_id,
                &updates,
                selected.supports_pinned_keyword,
            )?;
            changed |= store_for_finish.clear_unconfirmed_links(mailbox_id)?;
            let (target_unread, remote_unfetched) = reconciled_sync_counts(
                is_inbox,
                server_total,
                resolved_unseen,
                local_total,
                local_unseen,
                unfetched_unseen,
            );
            changed |= store_for_finish.set_mailbox_sync_counts(
                mailbox_id,
                server_total,
                target_unread,
                remote_unfetched,
            )?;
        }
        store_for_finish.save_mailbox_sync_state(
            mailbox_id,
            &MailboxSyncState {
                uidvalidity: selected.uid_validity,
                uidnext: status.map_or(selected.uid_next, |s| s.uid_next.max(selected.uid_next)),
                highest_modseq: if local_changes_pending {
                    state.highest_modseq.filter(|_| same_validity)
                } else {
                    selected
                        .highest_modseq
                        .or(status.and_then(|s| s.highest_modseq))
                },
                sync_since: window_start,
                synced_at: (!local_changes_pending).then(now_millis),
            },
        )?;
        Ok(changed)
    })
    .await?;
    if final_changed {
        events.mailboxes_changed([mailbox.id]);
    }
    Ok(())
}

#[cfg(test)]
mod muted_routing_tests {
    use super::*;
    use mail_model::{
        Account, Address, Authentication, Flags, ParsedHeaders, RemoteMailbox, Security,
        ServerEndpoint, ThreadFilter, ThreadScope,
    };

    fn test_account(id: &str, email: &str) -> Account {
        Account {
            id: id.into(),
            email: email.into(),
            display_name: "Alice".into(),
            username: email.into(),
            smtp_username: None,
            imap: ServerEndpoint {
                host: "imap.example.com".into(),
                port: 993,
                security: Security::Tls,
            },
            smtp: ServerEndpoint {
                host: "smtp.example.com".into(),
                port: 465,
                security: Security::Tls,
            },
            color: 0,
            created_at: 1,
            authentication: Authentication::Password,
            oauth_server: None,
            sync_window_days: 0,
        }
    }

    fn temp_store() -> (Store, std::path::PathBuf) {
        let dir = std::env::temp_dir().join(format!("puremail_mute_test_{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&dir).unwrap();
        let store = Store::open(&dir.join("mail.db")).unwrap();
        (store, dir)
    }

    fn fetched_msg(
        uid: u32,
        msg_id: &str,
        refs: &[&str],
        to: &[&str],
        cc: &[&str],
        ts: i64,
    ) -> FetchedMessage {
        FetchedMessage {
            uid,
            flags: Flags::default(),
            internal_date: Some(ts),
            size: 128,
            headers: ParsedHeaders {
                message_id: Some(msg_id.into()),
                references: refs.iter().map(|s| (*s).to_owned()).collect(),
                subject: Some(format!("Thread {uid}")),
                from: vec![Address {
                    name: Some("Bob".into()),
                    email: "bob@example.com".into(),
                }],
                to: to
                    .iter()
                    .map(|e| Address {
                        name: None,
                        email: (*e).to_owned(),
                    })
                    .collect(),
                cc: cc
                    .iter()
                    .map(|e| Address {
                        name: None,
                        email: (*e).to_owned(),
                    })
                    .collect(),
                ..ParsedHeaders::default()
            },
        }
    }

    #[test]
    fn auto_route_muted_threads_archives_reply_and_unmutes_when_directly_addressed_or_aliased() {
        let (store, dir) = temp_store();
        store
            .insert_account(&test_account("acc1", "alice@example.com"))
            .unwrap();
        store
            .set_account_aliases("acc1", &["alice.alias@example.com".into()])
            .unwrap();
        store
            .replace_mailboxes(
                "acc1",
                &[
                    RemoteMailbox {
                        remote_name: "INBOX".into(),
                        name: "INBOX".into(),
                        depth: 0,
                        role: Some(MailboxRole::Inbox),
                        selectable: true,
                    },
                    RemoteMailbox {
                        remote_name: "Archive".into(),
                        name: "Archive".into(),
                        depth: 0,
                        role: Some(MailboxRole::Archive),
                        selectable: true,
                    },
                ],
            )
            .unwrap();
        let inbox = store
            .mailbox_by_role("acc1", MailboxRole::Inbox)
            .unwrap()
            .unwrap()
            .id;
        let archive = store
            .mailbox_by_role("acc1", MailboxRole::Archive)
            .unwrap()
            .unwrap()
            .id;

        // Seed 3 threads and mute all 3.
        store
            .insert_messages(
                "acc1",
                inbox,
                &[
                    fetched_msg(1, "t1@x", &[], &["team@example.com"], &[], 1_000),
                    fetched_msg(2, "t2@x", &[], &["team@example.com"], &[], 2_000),
                    fetched_msg(3, "t3@x", &[], &["team@example.com"], &[], 3_000),
                ],
            )
            .unwrap();
        let threads = store
            .list_threads(
                ThreadScope::Unified,
                &ThreadFilter::default(),
                None,
                None,
                10,
            )
            .unwrap()
            .threads;
        let t1 = threads
            .iter()
            .find(|t| t.latest.subject.as_deref() == Some("Thread 1"))
            .unwrap()
            .thread_id;
        let t2 = threads
            .iter()
            .find(|t| t.latest.subject.as_deref() == Some("Thread 2"))
            .unwrap()
            .thread_id;
        let t3 = threads
            .iter()
            .find(|t| t.latest.subject.as_deref() == Some("Thread 3"))
            .unwrap()
            .thread_id;
        store.set_threads_muted(&[t1, t2, t3], true, 4_000).unwrap();

        // Incoming replies:
        // uid 11 on t1: still to team@example.com -> auto-archived, stays muted.
        // uid 12 on t2: primary address in To -> unmuted, stays in Inbox.
        // uid 13 on t3: alias in Cc -> unmuted, stays in Inbox.
        let replies = vec![
            fetched_msg(11, "r1@x", &["t1@x"], &["team@example.com"], &[], 5_000),
            fetched_msg(12, "r2@x", &["t2@x"], &["ALICE@example.com"], &[], 6_000),
            fetched_msg(
                13,
                "r3@x",
                &["t3@x"],
                &["team@example.com"],
                &["alice.alias@example.com"],
                7_000,
            ),
        ];
        store.insert_messages("acc1", inbox, &replies).unwrap();

        let (routed_archive_id, muted_uids) =
            auto_route_muted_threads(&store, "acc1", inbox, &replies, &[], &HashSet::new())
                .unwrap();

        assert_eq!(routed_archive_id, Some(archive));
        assert!(muted_uids.contains(&11));
        assert!(!muted_uids.contains(&12));
        assert!(!muted_uids.contains(&13));

        assert!(store.is_thread_muted(t1).unwrap());
        assert!(!store.is_thread_muted(t2).unwrap());
        assert!(!store.is_thread_muted(t3).unwrap());

        let archive_threads = store
            .list_threads(
                ThreadScope::Mailbox(archive),
                &ThreadFilter::default(),
                None,
                None,
                10,
            )
            .unwrap()
            .threads;
        assert_eq!(archive_threads.len(), 1);
        assert_eq!(archive_threads[0].thread_id, t1);
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn auto_route_muted_threads_without_archive_folder_keeps_message_locally_hidden() {
        let (store, dir) = temp_store();
        store
            .insert_account(&test_account("acc1", "alice@example.com"))
            .unwrap();
        store
            .replace_mailboxes(
                "acc1",
                &[RemoteMailbox {
                    remote_name: "INBOX".into(),
                    name: "INBOX".into(),
                    depth: 0,
                    role: Some(MailboxRole::Inbox),
                    selectable: true,
                }],
            )
            .unwrap();
        let inbox = store
            .mailbox_by_role("acc1", MailboxRole::Inbox)
            .unwrap()
            .unwrap()
            .id;

        store
            .insert_messages(
                "acc1",
                inbox,
                &[fetched_msg(
                    1,
                    "t1@x",
                    &[],
                    &["team@example.com"],
                    &[],
                    1_000,
                )],
            )
            .unwrap();
        let t1 = store
            .list_threads(
                ThreadScope::Unified,
                &ThreadFilter::default(),
                None,
                None,
                10,
            )
            .unwrap()
            .threads[0]
            .thread_id;
        store.set_threads_muted(&[t1], true, 2_000).unwrap();

        let replies = vec![fetched_msg(
            2,
            "r1@x",
            &["t1@x"],
            &["team@example.com"],
            &[],
            3_000,
        )];
        store.insert_messages("acc1", inbox, &replies).unwrap();

        let (routed_archive_id, muted_uids) =
            auto_route_muted_threads(&store, "acc1", inbox, &replies, &[], &HashSet::new())
                .unwrap();

        assert_eq!(routed_archive_id, None);
        assert!(muted_uids.contains(&2));
        assert!(store.is_thread_muted(t1).unwrap());
        // Hidden from default Inbox, NOT deleted, visible in Muted view.
        assert!(
            store
                .list_threads(
                    ThreadScope::Unified,
                    &ThreadFilter::default(),
                    None,
                    None,
                    10
                )
                .unwrap()
                .threads
                .is_empty()
        );
        let muted_threads = store
            .list_threads(ThreadScope::Muted, &ThreadFilter::default(), None, None, 10)
            .unwrap()
            .threads;
        assert_eq!(muted_threads.len(), 1);
        assert_eq!(muted_threads[0].message_count, 2);
        let _ = std::fs::remove_dir_all(dir);
    }
}

#[cfg(test)]
#[path = "../../../tests/mail_sync/worker.rs"]
mod tests;
