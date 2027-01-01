mod credentials;
mod events;
mod inbox_rules;
mod operations;
mod worker;

use std::collections::{BTreeMap, BTreeSet, HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicI64, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard, RwLock};
use std::time::Duration;

use mail_mime::{AttachmentContent, OutgoingMessage};
use mail_model::{
    Account, AccountConfig, Address, Authentication, Category, CoreEvent, Credential, DeliveryMode,
    DigestEnqueueItem, DigestItem, Draft, EmailSummary, Error, Keyword, MAX_ATTACHMENTS_BYTES,
    Mailbox, MailboxRole, NewMessage, OutboxMessage, OutboxStatus, OutgoingAttachment,
    ParsedSearchQuery, RemoteSearchResult, RenderedBody, Result, SearchHit, ServerConfig,
    StreamNotificationState, StreamRule, StreamScopeKind, StreamStateKey, ThreadFilter, ThreadKey,
    ThreadPage, ThreadRelocation, ThreadScope, UnsubscribeOutcome, now_millis,
};
use mail_store::{OutboxOperation, Store, WriteTx};
use tokio::runtime::Handle;
use tokio::sync::{Notify, Semaphore, mpsc, oneshot};
use tokio::task::JoinHandle;

use credentials::TokenCache;
pub use events::EventSink;
use events::Events;
pub use mail_auth::oauth::SignInRequest;
use mail_auth::oauth::{self, Grant, Identity, PendingSignIn};
pub use mail_model::ThreadRef;
use operations::Operation;
use worker::{Command, Heartbeat, Secret, Worker};

const PERIODIC_SYNC_INTERVAL: Duration = Duration::from_secs(10 * 60);
const PERIODIC_SYNC_INTERVAL_FALLBACK: Duration = Duration::from_secs(3 * 60);
const IDLE_RENEWAL: Duration = Duration::from_secs(14 * 60);
const IDLE_BACKOFF_SECS: [u64; 5] = [15, 30, 60, 300, 900];
const UNSUBSCRIBE_TIMEOUT: Duration = Duration::from_secs(15);
const STALLED_WORKER_TIMEOUT_MS: i64 = 20 * 60 * 1000;
pub(crate) const BACKGROUND_BLOCKING_PERMITS: usize = 4;
const BODY_TOUCH_FLUSH_INTERVAL: Duration = Duration::from_millis(500);

pub(crate) async fn run_blocking<T, F>(work: F) -> Result<T>
where
    T: Send + 'static,
    F: FnOnce() -> Result<T> + Send + 'static,
{
    tokio::task::spawn_blocking(work)
        .await
        .map_err(|error| Error::Storage(error.to_string()))?
}

pub(crate) async fn run_bg_blocking<T, F>(semaphore: &Arc<Semaphore>, work: F) -> Result<T>
where
    T: Send + 'static,
    F: FnOnce() -> Result<T> + Send + 'static,
{
    let permit = semaphore
        .clone()
        .acquire_owned()
        .await
        .map_err(|_| Error::Cancelled)?;
    tokio::task::spawn_blocking(move || {
        let _permit = permit;
        work()
    })
    .await
    .map_err(|error| Error::Storage(error.to_string()))?
}

pub(crate) async fn run_bg_blocking_opt<T, F>(
    semaphore: Option<Arc<Semaphore>>,
    work: F,
) -> Result<T>
where
    T: Send + 'static,
    F: FnOnce() -> Result<T> + Send + 'static,
{
    match semaphore {
        Some(sem) => run_bg_blocking(&sem, work).await,
        None => run_blocking(work).await,
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum Destination {
    Mailbox(i64),
    Inbox,
    Archive,
    Junk,
    Trash,
    PermanentDelete,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Relocation {
    pub email_ids: Vec<i64>,
    pub target_mailbox_id: Option<i64>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct EmailMove {
    pub email_ids: Vec<i64>,
    pub from_mailbox_id: i64,
    pub destination: Destination,
}

struct Built {
    raw: String,
    message_id: String,
    envelope_from: String,
    recipients: Vec<String>,
}

struct AccountHandle {
    account: Account,
    secret: Secret,
    smtp_secret: Secret,
    tokens: TokenCache,
    commands: mpsc::UnboundedSender<Command>,
    worker: JoinHandle<()>,
    heartbeat: Heartbeat,
    idle: Option<JoinHandle<()>>,
    idle_refresh: Arc<Notify>,
    idle_unsupported: Arc<AtomicBool>,
    secret_version: Arc<AtomicU64>,
}

impl AccountHandle {
    fn stalled(&self, before: i64) -> bool {
        let busy_since = self.heartbeat.load(Ordering::SeqCst);
        self.worker.is_finished() || (busy_since != 0 && busy_since <= before)
    }
}

type InFlightBodyRx = tokio::sync::watch::Receiver<Option<Result<RenderedBody>>>;
type InFlightBodyTx = tokio::sync::watch::Sender<Option<Result<RenderedBody>>>;

struct BodyFlightGuard<'a> {
    map: &'a Mutex<HashMap<i64, InFlightBodyRx>>,
    email_id: i64,
    tx: Option<InFlightBodyTx>,
}

impl BodyFlightGuard<'_> {
    fn finish(mut self, result: Result<RenderedBody>) -> Result<RenderedBody> {
        self.map
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
            .remove(&self.email_id);
        if let Some(tx) = self.tx.take() {
            let _ = tx.send(Some(result.clone()));
        }
        result
    }
}

impl Drop for BodyFlightGuard<'_> {
    fn drop(&mut self) {
        if let Some(tx) = self.tx.take() {
            self.map
                .lock()
                .unwrap_or_else(|poisoned| poisoned.into_inner())
                .remove(&self.email_id);
            let _ = tx.send(Some(Err(Error::Cancelled)));
        }
    }
}

pub struct Engine {
    store: Arc<Store>,
    runtime: Handle,
    events: Events,
    accounts: Mutex<HashMap<String, AccountHandle>>,
    in_flight_bodies: Mutex<HashMap<i64, InFlightBodyRx>>,
    bg_blocking: Arc<Semaphore>,
    pending_body_touches: Arc<Mutex<HashMap<i64, i64>>>,
    body_touch_notify: Arc<Notify>,
    body_touch_flusher: Mutex<Option<JoinHandle<()>>>,
    foreground: Arc<AtomicBool>,
    background_watch: Arc<AtomicBool>,
    backgrounded_at: AtomicI64,
    ticker: Mutex<Option<JoinHandle<()>>>,
    pending_sign_in: Mutex<Option<PendingAccount>>,
    startup_failed_sends: Mutex<Vec<OutboxOperation>>,
}

struct PendingAccount {
    sign_in: PendingSignIn,
    email: Option<String>,
    servers: Option<ServerConfig>,
}

impl Drop for Engine {
    fn drop(&mut self) {
        if let Some(flusher) = self
            .body_touch_flusher
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
            .take()
        {
            flusher.abort();
        }
        self.flush_pending_body_touches();
        if let Some(ticker) = self
            .ticker
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
            .take()
        {
            ticker.abort();
        }
        for handle in self.accounts().values_mut() {
            handle.worker.abort();
            if let Some(idle) = handle.idle.take() {
                idle.abort();
            }
        }
    }
}

impl Engine {
    pub fn open(data_directory: &Path, runtime: Handle) -> Result<Arc<Engine>> {
        std::fs::create_dir_all(data_directory)
            .map_err(|error| Error::Storage(error.to_string()))?;
        let store = Arc::new(Store::open(&data_directory.join("mail.db"))?);
        let mut startup_failed_sends = store.reset_in_flight_operations(None)?;
        startup_failed_sends.extend(store.recover_stale_edit_paused_operations(now_millis())?);
        let indexer = store.clone();
        runtime.spawn_blocking(move || {
            while indexer.index_text_without_spaces().unwrap_or(false) {
                std::thread::sleep(std::time::Duration::from_millis(10));
            }
        });
        let bg_blocking = Arc::new(Semaphore::new(BACKGROUND_BLOCKING_PERMITS));
        let pending_body_touches: Arc<Mutex<HashMap<i64, i64>>> = Arc::default();
        let body_touch_notify = Arc::new(Notify::new());
        let flusher_store = store.clone();
        let flusher_pending = pending_body_touches.clone();
        let flusher_notify = body_touch_notify.clone();
        let flusher_sem = bg_blocking.clone();
        let body_touch_flusher = runtime.spawn(async move {
            loop {
                flusher_notify.notified().await;
                tokio::time::sleep(BODY_TOUCH_FLUSH_INTERVAL).await;
                let batch: Vec<(i64, i64)> = {
                    let mut pending = flusher_pending
                        .lock()
                        .unwrap_or_else(|poisoned| poisoned.into_inner());
                    pending.drain().collect()
                };
                if !batch.is_empty() {
                    let store = flusher_store.clone();
                    let _ = run_bg_blocking(&flusher_sem, move || {
                        store.touch_body_access_batch(&batch)
                    })
                    .await;
                }
            }
        });
        let engine = Arc::new(Engine {
            store,
            runtime,
            events: Events::start(),
            accounts: Mutex::default(),
            in_flight_bodies: Mutex::default(),
            bg_blocking,
            pending_body_touches,
            body_touch_notify,
            body_touch_flusher: Mutex::new(Some(body_touch_flusher)),
            foreground: Arc::default(),
            background_watch: Arc::default(),
            backgrounded_at: AtomicI64::new(0),
            ticker: Mutex::default(),
            pending_sign_in: Mutex::default(),
            startup_failed_sends: Mutex::new(startup_failed_sends),
        });
        for account in engine.store.list_accounts()? {
            engine.start_worker(account, None, None);
        }
        Ok(engine)
    }

    fn record_body_touch(&self, email_id: i64, now_ms: i64) {
        let should_notify = {
            let mut pending = self
                .pending_body_touches
                .lock()
                .unwrap_or_else(|poisoned| poisoned.into_inner());
            let was_empty = pending.is_empty();
            pending
                .entry(email_id)
                .and_modify(|ts| *ts = (*ts).max(now_ms))
                .or_insert(now_ms);
            was_empty
        };
        if should_notify {
            self.body_touch_notify.notify_one();
        }
    }

    fn flush_pending_body_touches(&self) {
        let batch: Vec<(i64, i64)> = {
            let mut pending = self
                .pending_body_touches
                .lock()
                .unwrap_or_else(|poisoned| poisoned.into_inner());
            pending.drain().collect()
        };
        if !batch.is_empty() {
            let _ = self.store.touch_body_access_batch(&batch);
        }
    }

    pub fn set_event_sink(&self, sink: EventSink) {
        self.events.set_sink(sink);
        let startup_failed: Vec<OutboxOperation> = self
            .startup_failed_sends
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
            .drain(..)
            .collect();
        for op in startup_failed {
            emit_outbox_failed_op(&self.store, &self.events, &op);
        }
    }

    fn accounts(&self) -> MutexGuard<'_, HashMap<String, AccountHandle>> {
        self.accounts
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    fn start_worker(&self, account: Account, secret: Option<String>, token: Option<(String, i64)>) {
        let handle = self.spawn_worker(
            account,
            Arc::new(RwLock::new(secret)),
            Arc::new(RwLock::new(None)),
            TokenCache::with_mail(token),
            None,
            Arc::default(),
            Arc::default(),
        );
        self.accounts().insert(handle.account.id.clone(), handle);
    }

    #[allow(clippy::too_many_arguments)]
    fn spawn_worker(
        &self,
        account: Account,
        secret: Secret,
        smtp_secret: Secret,
        tokens: TokenCache,
        idle: Option<JoinHandle<()>>,
        idle_unsupported: Arc<AtomicBool>,
        secret_version: Arc<AtomicU64>,
    ) -> AccountHandle {
        let (commands, receiver) = mpsc::unbounded_channel();
        let worker = Worker::new(
            account.clone(),
            secret.clone(),
            smtp_secret.clone(),
            tokens.clone(),
            self.store.clone(),
            self.events.clone(),
            receiver,
            self.bg_blocking.clone(),
        );
        let heartbeat = worker.heartbeat.clone();
        AccountHandle {
            worker: self.runtime.spawn(worker.run()),
            account,
            secret,
            smtp_secret,
            tokens,
            commands,
            heartbeat,
            idle,
            idle_refresh: Arc::default(),
            idle_unsupported,
            secret_version,
        }
    }

    fn restart_stalled_workers(&self, before: i64) {
        let mut restarted_account_ids = Vec::new();
        for handle in self.accounts().values_mut() {
            if !handle.stalled(before) {
                continue;
            }
            handle.worker.abort();
            if let Some(idle) = handle.idle.take() {
                idle.abort();
            }
            let account_id = handle.account.id.clone();
            restarted_account_ids.push(account_id.clone());
            *handle = self.spawn_worker(
                handle.account.clone(),
                handle.secret.clone(),
                handle.smtp_secret.clone(),
                handle.tokens.clone(),
                None,
                handle.idle_unsupported.clone(),
                handle.secret_version.clone(),
            );
            let store = self.store.clone();
            let events = self.events.clone();
            let commands = handle.commands.clone();
            self.runtime.spawn_blocking(move || {
                if let Ok(failed_sends) = store.reset_in_flight_operations(Some(&account_id)) {
                    for op in failed_sends {
                        emit_outbox_failed_op(&store, &events, &op);
                    }
                }
                let _ = commands.send(Command::Sync {
                    mailbox_ids: None,
                    force: false,
                });
            });
        }
        if self.watching() {
            for account_id in restarted_account_ids {
                self.start_idle(&account_id);
            }
        }
    }

    fn dispatch(&self, account_id: &str, command: Command) {
        if let Some(handle) = self.accounts().get(account_id) {
            let _ = handle.commands.send(command);
        }
    }

    async fn request<T>(
        &self,
        account_id: &str,
        command: impl FnOnce(oneshot::Sender<Result<T>>) -> Command,
    ) -> Result<T> {
        let (reply, response) = oneshot::channel();
        self.dispatch(account_id, command(reply));
        response.await.map_err(|_| Error::NotFound)?
    }

    pub async fn discover(&self, email: &str) -> Result<ServerConfig> {
        mail_auth::discover(email).await
    }

    pub async fn add_account(
        &self,
        config: AccountConfig,
        secret: String,
        smtp_secret: Option<String>,
    ) -> Result<Account> {
        self.ensure_new(&config.email).await?;
        let credential = Credential::Password(secret.clone());
        let smtp_credential =
            Credential::Password(smtp_secret.clone().unwrap_or_else(|| secret.clone()));
        let smtp_username = config.smtp_username.as_deref().unwrap_or(&config.username);
        verify_imap_and_smtp(
            proto_imap::connect(&config.imap, &config.username, &credential),
            proto_smtp::verify(&config.smtp, smtp_username, &smtp_credential),
            spawn_imap_logout,
        )
        .await?;
        let store = self.store.clone();
        let color = run_blocking(move || store.next_account_color()).await?;
        let account = Account {
            id: uuid::Uuid::new_v4().to_string(),
            email: config.email.trim().to_owned(),
            display_name: config.display_name.trim().to_owned(),
            username: config.username,
            smtp_username: config.smtp_username,
            imap: config.imap,
            smtp: config.smtp,
            color,
            created_at: now_millis(),
            authentication: Authentication::Password,
            oauth_server: None,
            sync_window_days: mail_model::DEFAULT_SYNC_WINDOW_DAYS,
        };
        self.register(&account, secret, None).await?;
        if let Some(smtp_secret) = smtp_secret {
            self.unlock_smtp(&account.id, smtp_secret);
        }
        Ok(account)
    }

    async fn ensure_new(&self, email: &str) -> Result<()> {
        let store = self.store.clone();
        let email = email.to_owned();
        if run_blocking(move || store.has_account_for(&email)).await? {
            return Err(Error::AccountExists);
        }
        Ok(())
    }

    async fn register(
        &self,
        account: &Account,
        secret: String,
        token: Option<(String, i64)>,
    ) -> Result<()> {
        let store = self.store.clone();
        let account_for_store = account.clone();
        let now = now_millis();
        run_blocking(move || {
            store.insert_account(&account_for_store)?;
            store.set_notified_until(&account_for_store.id, now)?;
            Ok(())
        })
        .await?;
        self.start_worker(account.clone(), Some(secret), token);
        if self.watching() {
            self.start_idle(&account.id);
        }
        self.dispatch(
            &account.id,
            Command::Sync {
                mailbox_ids: None,
                force: true,
            },
        );
        self.events.emit(CoreEvent::AccountsChanged);
        Ok(())
    }

    pub fn begin_sign_in(
        &self,
        provider: Authentication,
        login_hint: Option<String>,
    ) -> Result<SignInRequest> {
        let (request, sign_in) = oauth::begin(provider, login_hint.as_deref())?;
        self.remember(PendingAccount {
            sign_in,
            email: None,
            servers: None,
        });
        Ok(request)
    }

    fn remember(&self, pending: PendingAccount) {
        *self
            .pending_sign_in
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner()) = Some(pending);
    }

    pub async fn probe_oauth(
        &self,
        email: &str,
        imap: &mail_model::ServerEndpoint,
    ) -> Result<Option<String>> {
        let Some(configuration) = proto_imap::oauth_configuration(imap, email).await? else {
            return Ok(None);
        };
        Ok(mail_auth::server::discover(&configuration)
            .await
            .ok()
            .map(|metadata| metadata.issuer))
    }

    pub async fn test_connection(
        &self,
        email: &str,
        servers: &ServerConfig,
        secret: Option<&str>,
        smtp_secret: Option<&str>,
    ) -> mail_model::ConnectionTestResult {
        const STAGE_TIMEOUT: Duration = Duration::from_secs(15);

        let email = email.trim();
        let imap_username = if servers.username.trim().is_empty() {
            email
        } else {
            servers.username.trim()
        };
        let smtp_username = servers
            .smtp_username
            .as_deref()
            .map(str::trim)
            .filter(|value| !value.is_empty())
            .unwrap_or(imap_username);

        let imap_secret = secret.filter(|value| !value.is_empty());
        let effective_smtp_secret = smtp_secret
            .filter(|value| !value.is_empty())
            .or(imap_secret);

        let secrets_to_redact: Vec<&str> = [imap_secret, effective_smtp_secret]
            .into_iter()
            .flatten()
            .collect();

        let imap_future = async {
            if let Some(password) = imap_secret {
                let credential = Credential::Password(password.to_owned());
                match tokio::time::timeout(
                    STAGE_TIMEOUT,
                    proto_imap::connect(&servers.imap, imap_username, &credential),
                )
                .await
                {
                    Ok(Ok(connection)) => {
                        tokio::spawn(async move {
                            let _ =
                                tokio::time::timeout(Duration::from_secs(3), connection.logout())
                                    .await;
                        });
                        (
                            mail_model::ConnectionStageOutcome {
                                status: mail_model::ConnectionStageStatus::Authenticated,
                                error_kind: None,
                                detail: None,
                            },
                            None,
                        )
                    }
                    Ok(Err(error)) => (classify_stage_error(&error, &secrets_to_redact), None),
                    Err(_) => (
                        mail_model::ConnectionStageOutcome {
                            status: mail_model::ConnectionStageStatus::Failed,
                            error_kind: Some(mail_model::ConnectionStageErrorKind::Timeout),
                            detail: None,
                        },
                        None,
                    ),
                }
            } else {
                match tokio::time::timeout(
                    STAGE_TIMEOUT,
                    proto_imap::oauth_configuration(&servers.imap, email),
                )
                .await
                {
                    Ok(Ok(configuration)) => {
                        let issuer = match configuration {
                            Some(config_url) => tokio::time::timeout(
                                STAGE_TIMEOUT,
                                mail_auth::server::discover(&config_url),
                            )
                            .await
                            .ok()
                            .and_then(std::result::Result::ok)
                            .map(|metadata| metadata.issuer),
                            None => None,
                        };
                        (
                            mail_model::ConnectionStageOutcome {
                                status: mail_model::ConnectionStageStatus::Reachable,
                                error_kind: None,
                                detail: None,
                            },
                            issuer,
                        )
                    }
                    Ok(Err(error)) => (classify_stage_error(&error, &secrets_to_redact), None),
                    Err(_) => (
                        mail_model::ConnectionStageOutcome {
                            status: mail_model::ConnectionStageStatus::Failed,
                            error_kind: Some(mail_model::ConnectionStageErrorKind::Timeout),
                            detail: None,
                        },
                        None,
                    ),
                }
            }
        };

        let smtp_future = async {
            if let Some(password) = effective_smtp_secret {
                let credential = Credential::Password(password.to_owned());
                match tokio::time::timeout(
                    STAGE_TIMEOUT,
                    proto_smtp::verify(&servers.smtp, smtp_username, &credential),
                )
                .await
                {
                    Ok(Ok(())) => mail_model::ConnectionStageOutcome {
                        status: mail_model::ConnectionStageStatus::Authenticated,
                        error_kind: None,
                        detail: None,
                    },
                    Ok(Err(error)) => classify_stage_error(&error, &secrets_to_redact),
                    Err(_) => mail_model::ConnectionStageOutcome {
                        status: mail_model::ConnectionStageStatus::Failed,
                        error_kind: Some(mail_model::ConnectionStageErrorKind::Timeout),
                        detail: None,
                    },
                }
            } else {
                match tokio::time::timeout(STAGE_TIMEOUT, proto_smtp::probe(&servers.smtp)).await {
                    Ok(Ok(())) => mail_model::ConnectionStageOutcome {
                        status: mail_model::ConnectionStageStatus::Reachable,
                        error_kind: None,
                        detail: None,
                    },
                    Ok(Err(error)) => classify_stage_error(&error, &secrets_to_redact),
                    Err(_) => mail_model::ConnectionStageOutcome {
                        status: mail_model::ConnectionStageStatus::Failed,
                        error_kind: Some(mail_model::ConnectionStageErrorKind::Timeout),
                        detail: None,
                    },
                }
            }
        };

        let ((imap, oauth_issuer), smtp) = tokio::join!(imap_future, smtp_future);

        mail_model::ConnectionTestResult {
            imap,
            smtp,
            oauth_issuer,
        }
    }

    pub async fn begin_server_sign_in(
        &self,
        email: &str,
        servers: ServerConfig,
    ) -> Result<SignInRequest> {
        let email = email.trim();
        self.ensure_new(email).await?;
        let configuration = proto_imap::oauth_configuration(&servers.imap, email)
            .await?
            .ok_or_else(|| Error::Server("this server does not offer OAuth sign-in".into()))?;
        let metadata = mail_auth::server::discover(&configuration).await?;
        let server = mail_auth::server::register(&metadata).await?;
        self.begin_at_server(&server, email, servers)
    }

    fn begin_at_server(
        &self,
        server: &mail_model::OAuthServer,
        email: &str,
        servers: ServerConfig,
    ) -> Result<SignInRequest> {
        let resources = mail_auth::server::served_resources(
            &server.issuer,
            &[servers.imap.host.as_str(), servers.smtp.host.as_str()],
        );
        let resources: Vec<&str> = resources.iter().map(String::as_str).collect();
        let (request, sign_in) = oauth::begin_server(server, email, &resources)?;
        self.remember(PendingAccount {
            sign_in,
            email: Some(email.to_owned()),
            servers: Some(servers),
        });
        Ok(request)
    }

    pub fn begin_account_sign_in(&self, account_id: &str) -> Result<SignInRequest> {
        let account = self.store.account(account_id)?;
        match (account.authentication, &account.oauth_server) {
            (Authentication::Password, _) => Err(Error::InvalidInput(
                "this account signs in with a password".into(),
            )),
            (Authentication::Server, Some(server)) => self.begin_at_server(
                server,
                &account.email,
                ServerConfig {
                    imap: account.imap.clone(),
                    smtp: account.smtp.clone(),
                    username: account.username.clone(),
                    smtp_username: None,
                },
            ),
            (Authentication::Server, None) => Err(Error::InvalidInput(
                "no OAuth server for this account".into(),
            )),
            (provider, _) => self.begin_sign_in(provider, Some(account.email)),
        }
    }

    async fn finish_sign_in(
        &self,
        callback_url: &str,
    ) -> Result<(PendingAccount, Grant, Identity, String)> {
        let pending = self
            .pending_sign_in
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
            .take()
            .ok_or_else(|| Error::InvalidInput("no sign-in in progress".into()))?;
        let code = oauth::authorization_code(callback_url, &pending.sign_in)?;
        let grant = oauth::exchange(&pending.sign_in, &code).await?;
        let identity = grant
            .identity
            .clone()
            .or_else(|| {
                pending.email.clone().map(|email| Identity {
                    email,
                    name: None,
                    tenant: None,
                })
            })
            .ok_or_else(|| Error::Server("the provider did not give the address".into()))?;
        let refresh_token = grant
            .refresh_token
            .clone()
            .ok_or_else(|| Error::Server("the provider did not allow offline access".into()))?;
        Ok((pending, grant, identity, refresh_token))
    }

    pub async fn add_oauth_account(
        &self,
        callback_url: &str,
        display_name: &str,
    ) -> Result<Account> {
        let (pending, grant, identity, refresh_token) = self.finish_sign_in(callback_url).await?;
        let authentication = pending.sign_in.provider;
        self.ensure_new(&identity.email).await?;
        let config = match pending.servers {
            Some(mut servers) => {
                if servers.username.trim().is_empty() {
                    servers.username = identity.email.clone();
                }
                servers
            }
            None => oauth::servers(authentication, &identity),
        };
        let credential = credentials::token_credential(authentication, grant.access_token.clone());
        verify_oauth_imap_and_smtp(
            proto_imap::connect(&config.imap, &config.username, &credential),
            proto_smtp::verify(&config.smtp, &config.username, &credential),
            &config.imap.host,
            &config.smtp.host,
            &identity.email,
            spawn_imap_logout,
        )
        .await?;
        let display_name = [display_name, identity.name.as_deref().unwrap_or_default()]
            .into_iter()
            .map(str::trim)
            .find(|name| !name.is_empty())
            .unwrap_or(&identity.email)
            .to_owned();
        let store = self.store.clone();
        let color = run_blocking(move || store.next_account_color()).await?;
        let account = Account {
            id: uuid::Uuid::new_v4().to_string(),
            email: identity.email.clone(),
            display_name,
            username: config.username,
            smtp_username: None,
            imap: config.imap,
            smtp: config.smtp,
            color,
            created_at: now_millis(),
            authentication,
            oauth_server: pending.sign_in.server,
            sync_window_days: mail_model::DEFAULT_SYNC_WINDOW_DAYS,
        };
        self.register(
            &account,
            refresh_token.clone(),
            Some((grant.access_token, grant.expires_at)),
        )
        .await?;
        self.events.emit(CoreEvent::SecretChanged {
            account_id: account.id.clone(),
            secret: refresh_token,
        });
        Ok(account)
    }

    pub async fn reauthorize(&self, account_id: &str, callback_url: &str) -> Result<()> {
        let store = self.store.clone();
        let account_id_owned = account_id.to_owned();
        let account = run_blocking(move || store.account(&account_id_owned)).await?;
        let (pending, grant, identity, refresh_token) = self.finish_sign_in(callback_url).await?;
        let authentication = pending.sign_in.provider;
        if authentication != account.authentication
            || !identity.email.eq_ignore_ascii_case(&account.email)
        {
            return Err(Error::InvalidInput(format!(
                "signed in as {}",
                identity.email
            )));
        }
        let connection = proto_imap::connect(
            &account.imap,
            &account.username,
            &credentials::token_credential(authentication, grant.access_token.clone()),
        )
        .await
        .map_err(|error| refused_sign_in(error, &account.imap.host, &identity.email))?;
        connection.logout().await;
        let tokens = self
            .accounts()
            .get(account_id)
            .map(|handle| handle.tokens.clone());
        if let Some(tokens) = tokens {
            tokens.set_mail(grant.access_token, grant.expires_at).await;
        }
        self.unlock_account(account_id, refresh_token.clone());
        self.events.emit(CoreEvent::SecretChanged {
            account_id: account_id.to_owned(),
            secret: refresh_token,
        });
        self.dispatch(
            account_id,
            Command::Sync {
                mailbox_ids: None,
                force: true,
            },
        );
        Ok(())
    }

    pub fn unlock_account(&self, account_id: &str, secret: String) {
        let commands = match self.accounts().get(account_id) {
            Some(handle) => {
                *handle
                    .secret
                    .write()
                    .unwrap_or_else(|poisoned| poisoned.into_inner()) = Some(secret);
                handle.secret_version.fetch_add(1, Ordering::SeqCst);
                handle.idle_refresh.notify_one();
                Some(handle.commands.clone())
            }
            None => None,
        };
        if let Some(commands) = commands {
            let store = self.store.clone();
            let id = account_id.to_owned();
            self.runtime.spawn_blocking(move || {
                let _ = store.reset_operation_retries(&id);
                let _ = commands.send(Command::DrainOperations);
            });
            if self.watching() {
                self.start_idle(account_id);
                self.dispatch(
                    account_id,
                    Command::Sync {
                        mailbox_ids: None,
                        force: false,
                    },
                );
            }
        }
    }

    pub fn unlock_smtp(&self, account_id: &str, secret: String) {
        if let Some(handle) = self.accounts().get(account_id) {
            *handle
                .smtp_secret
                .write()
                .unwrap_or_else(|poisoned| poisoned.into_inner()) = Some(secret);
        }
    }

    pub async fn update_servers(
        &self,
        account_id: &str,
        servers: ServerConfig,
        secret: Option<String>,
        smtp_secret: Option<String>,
    ) -> Result<()> {
        let store = self.store.clone();
        let account_id_owned = account_id.to_owned();
        let account = run_blocking(move || store.account(&account_id_owned)).await?;
        if account.authentication != Authentication::Password {
            return Err(Error::InvalidInput(
                "only password accounts have server settings".into(),
            ));
        }
        let (held_secret, held_smtp_secret) = self
            .accounts()
            .get(account_id)
            .map(|handle| (handle.secret.clone(), handle.smtp_secret.clone()))
            .ok_or(Error::NotFound)?;
        let read = |held: &Secret| {
            held.read()
                .unwrap_or_else(|poisoned| poisoned.into_inner())
                .clone()
        };
        let incoming = secret.or_else(|| read(&held_secret)).ok_or(Error::Auth)?;
        let outgoing = match servers.smtp_username {
            Some(_) => smtp_secret
                .clone()
                .or_else(|| read(&held_smtp_secret))
                .unwrap_or_else(|| incoming.clone()),
            None => incoming.clone(),
        };
        let imap_credential = Credential::Password(incoming.clone());
        let smtp_credential = Credential::Password(outgoing);
        let smtp_username = servers
            .smtp_username
            .as_deref()
            .unwrap_or(&servers.username);
        verify_imap_and_smtp(
            proto_imap::connect(&servers.imap, &servers.username, &imap_credential),
            proto_smtp::verify(&servers.smtp, smtp_username, &smtp_credential),
            spawn_imap_logout,
        )
        .await?;
        let store = self.store.clone();
        let account_id_owned = account_id.to_owned();
        let servers_for_store = servers.clone();
        let account = run_blocking(move || {
            store.update_servers(&account_id_owned, &servers_for_store)?;
            store.account(&account_id_owned)
        })
        .await?;
        *held_secret
            .write()
            .unwrap_or_else(|poisoned| poisoned.into_inner()) = Some(incoming);
        if servers.smtp_username.is_none() {
            *held_smtp_secret
                .write()
                .unwrap_or_else(|poisoned| poisoned.into_inner()) = None;
        } else if smtp_secret.is_some() {
            *held_smtp_secret
                .write()
                .unwrap_or_else(|poisoned| poisoned.into_inner()) = smtp_secret;
        }
        let has_handle = {
            let mut accounts = self.accounts();
            if let Some(handle) = accounts.get_mut(account_id) {
                handle.worker.abort();
                if let Some(idle) = handle.idle.take() {
                    idle.abort();
                }
                true
            } else {
                false
            }
        };
        if has_handle {
            self.reset_in_flight_and_emit_failed(account_id).await;
            if let Some(handle) = self.accounts().get_mut(account_id) {
                *handle = self.spawn_worker(
                    account,
                    handle.secret.clone(),
                    handle.smtp_secret.clone(),
                    handle.tokens.clone(),
                    None,
                    Arc::default(),
                    Arc::default(),
                );
            }
        }
        if self.watching() {
            self.start_idle(account_id);
        }
        self.dispatch(
            account_id,
            Command::Sync {
                mailbox_ids: None,
                force: true,
            },
        );
        self.events.emit(CoreEvent::AccountsChanged);
        Ok(())
    }

    async fn reset_in_flight_and_emit_failed(&self, account_id: &str) {
        let store = self.store.clone();
        let account_id_owned = account_id.to_owned();
        let (failed_sends, failed_count) = run_blocking(move || {
            prepare_reset_in_flight_failed_sends(&store, Some(&account_id_owned))
        })
        .await
        .unwrap_or_default();
        for failure in failed_sends {
            emit_outbox_failed_raw(
                &self.events,
                failure.op_id,
                failure.account_id,
                failure.subject,
                &failure.recipients,
                failure.error_message,
                failed_count,
            );
        }
    }

    pub fn list_accounts(&self) -> Result<Vec<Account>> {
        self.store.list_accounts()
    }

    pub fn rename_account(&self, account_id: &str, display_name: &str) -> Result<()> {
        self.store.rename_account(account_id, display_name.trim())?;
        self.events.emit(CoreEvent::AccountsChanged);
        Ok(())
    }

    pub fn set_account_color(&self, account_id: &str, color: u32) -> Result<()> {
        self.store.set_account_color(account_id, color)?;
        self.events.emit(CoreEvent::AccountsChanged);
        Ok(())
    }

    pub fn set_account_sync_window(&self, account_id: &str, sync_window_days: u32) -> Result<()> {
        let widened = self
            .store
            .set_account_sync_window_days(account_id, sync_window_days)?;
        self.events.emit(CoreEvent::AccountsChanged);
        if widened {
            self.dispatch(
                account_id,
                Command::Sync {
                    mailbox_ids: None,
                    force: true,
                },
            );
        }
        Ok(())
    }

    pub fn set_mailbox_sync_preferences(
        &self,
        mailbox_id: i64,
        sync_in_background: bool,
        notify_new_mail: bool,
    ) -> Result<Mailbox> {
        let (updated, sync_newly_enabled) = self.store.set_mailbox_sync_preferences(
            mailbox_id,
            sync_in_background,
            notify_new_mail,
        )?;
        self.events.mailboxes_changed([updated.id]);
        if sync_newly_enabled {
            self.dispatch(
                &updated.account_id,
                Command::Sync {
                    mailbox_ids: Some(vec![updated.id]),
                    force: true,
                },
            );
        }
        Ok(updated)
    }

    pub fn remove_account(&self, account_id: &str) -> Result<()> {
        if let Some(handle) = self.accounts().remove(account_id) {
            handle.worker.abort();
            if let Some(idle) = handle.idle {
                idle.abort();
            }
        }
        self.store.delete_account(account_id)?;
        self.events.emit(CoreEvent::AccountsChanged);
        Ok(())
    }

    pub fn list_mailboxes(&self, account_id: Option<&str>) -> Result<Vec<Mailbox>> {
        self.store.list_mailboxes(account_id)
    }

    pub async fn create_mailbox(
        &self,
        account_id: &str,
        name: &str,
        parent_mailbox_id: Option<i64>,
    ) -> Result<Mailbox> {
        proto_imap::validate_folder_leaf_name(name, None)?;
        let (reply, response) = oneshot::channel();
        {
            let accounts = self.accounts();
            let handle = accounts.get(account_id).ok_or(Error::NotFound)?;
            handle
                .commands
                .send(Command::CreateMailbox {
                    name: name.to_owned(),
                    parent_mailbox_id,
                    reply,
                })
                .map_err(|_| Error::Cancelled)?;
        }
        response.await.map_err(|_| Error::Cancelled)?
    }

    pub async fn rename_mailbox(&self, mailbox_id: i64, new_name: &str) -> Result<Mailbox> {
        proto_imap::validate_folder_leaf_name(new_name, None)?;
        let store = self.store.clone();
        let mailbox = run_blocking(move || store.mailbox(mailbox_id)).await?;
        if mailbox.role.is_some() {
            return Err(Error::InvalidInput(
                "system folders cannot be renamed".into(),
            ));
        }
        let (reply, response) = oneshot::channel();
        {
            let accounts = self.accounts();
            let handle = accounts.get(&mailbox.account_id).ok_or(Error::NotFound)?;
            handle
                .commands
                .send(Command::RenameMailbox {
                    mailbox_id,
                    new_name: new_name.to_owned(),
                    reply,
                })
                .map_err(|_| Error::Cancelled)?;
        }
        response.await.map_err(|_| Error::Cancelled)?
    }

    pub async fn delete_mailbox(&self, mailbox_id: i64) -> Result<()> {
        let store = self.store.clone();
        let mailbox = run_blocking(move || store.mailbox(mailbox_id)).await?;
        if mailbox.role.is_some() {
            return Err(Error::InvalidInput(
                "system folders cannot be deleted".into(),
            ));
        }
        let (reply, response) = oneshot::channel();
        {
            let accounts = self.accounts();
            let handle = accounts.get(&mailbox.account_id).ok_or(Error::NotFound)?;
            handle
                .commands
                .send(Command::DeleteMailbox { mailbox_id, reply })
                .map_err(|_| Error::Cancelled)?;
        }
        response.await.map_err(|_| Error::Cancelled)?
    }

    pub fn list_threads(
        &self,
        scope: ThreadScope,
        filter: &ThreadFilter,
        category: Option<Category>,
        cursor: Option<&str>,
        limit: u32,
    ) -> Result<ThreadPage> {
        self.list_threads_with_grouping(scope, filter, category, cursor, limit, true)
    }

    pub fn list_threads_with_grouping(
        &self,
        scope: ThreadScope,
        filter: &ThreadFilter,
        category: Option<Category>,
        cursor: Option<&str>,
        limit: u32,
        group_by_thread: bool,
    ) -> Result<ThreadPage> {
        self.store.list_threads_with_grouping(
            scope,
            filter,
            category,
            cursor,
            limit,
            group_by_thread,
        )
    }

    pub fn thread_summaries_by_ids(
        &self,
        thread_ids: &[i64],
        account_id: Option<&str>,
        preferred_mailbox_id: Option<i64>,
    ) -> Result<Vec<mail_model::ThreadSummary>> {
        self.store
            .thread_summaries_by_ids(thread_ids, account_id, preferred_mailbox_id)
    }

    pub fn unread_categories(
        &self,
        scope: ThreadScope,
        filter: &ThreadFilter,
    ) -> Result<Vec<Category>> {
        self.store.unread_categories(scope, filter)
    }

    pub fn list_inbox_items(
        &self,
        scope: ThreadScope,
        filter: &ThreadFilter,
        category: Option<Category>,
        cursor: Option<&str>,
        limit: u32,
        config: &mail_model::BurstBundleConfig,
    ) -> Result<mail_model::InboxListPage> {
        self.list_inbox_items_with_grouping(scope, filter, category, cursor, limit, config, true)
    }

    #[allow(clippy::too_many_arguments)]
    pub fn list_inbox_items_with_grouping(
        &self,
        scope: ThreadScope,
        filter: &ThreadFilter,
        category: Option<Category>,
        cursor: Option<&str>,
        limit: u32,
        config: &mail_model::BurstBundleConfig,
        group_by_thread: bool,
    ) -> Result<mail_model::InboxListPage> {
        self.store.list_inbox_items_with_grouping(
            scope,
            filter,
            category,
            cursor,
            limit,
            config,
            group_by_thread,
        )
    }

    pub fn list_pinned_threads(
        &self,
        scope: ThreadScope,
        filter: &ThreadFilter,
        category: Option<Category>,
    ) -> Result<Vec<mail_model::ThreadSummary>> {
        self.list_pinned_threads_with_grouping(scope, filter, category, true)
    }

    pub fn list_pinned_threads_with_grouping(
        &self,
        scope: ThreadScope,
        filter: &ThreadFilter,
        category: Option<Category>,
        group_by_thread: bool,
    ) -> Result<Vec<mail_model::ThreadSummary>> {
        self.store
            .list_pinned_threads_with_grouping(scope, filter, category, group_by_thread)
    }

    pub fn starred_thread_count(&self) -> Result<u32> {
        self.store.starred_thread_count()
    }

    pub fn muted_thread_count(&self) -> Result<u32> {
        self.store.muted_thread_count()
    }

    pub fn thread_is_muted(&self, thread_id: i64) -> Result<bool> {
        self.store.thread_is_muted(thread_id)
    }

    pub fn set_account_aliases(&self, account_id: &str, aliases: &[String]) -> Result<()> {
        self.store.set_account_aliases(account_id, aliases)
    }

    pub fn mute_thread(
        &self,
        mailbox_id: i64,
        thread_id: i64,
        hold: Duration,
    ) -> Result<ThreadRelocation> {
        let mut relocations = self.mute_threads(
            &[ThreadKey {
                mailbox_id,
                thread_id,
            }],
            hold,
        )?;
        Ok(relocations.pop().unwrap_or(ThreadRelocation {
            mailbox_id,
            email_ids: Vec::new(),
            target_mailbox_id: None,
        }))
    }

    pub fn mute_threads(
        &self,
        threads: &[ThreadKey],
        hold: Duration,
    ) -> Result<Vec<ThreadRelocation>> {
        if threads.is_empty() {
            return Ok(Vec::new());
        }
        let now_ms = now_millis();
        let not_before = now_ms + hold.as_millis() as i64;
        let (relocations, changed_mailboxes, affected_accounts) = self.store.write_tx(|tx| {
            let thread_ids: Vec<i64> = threads.iter().map(|key| key.thread_id).collect();
            let mut changed_mailboxes: BTreeSet<i64> = tx
                .set_threads_muted(&thread_ids, true, Some(now_ms))?
                .into_iter()
                .collect();

            let mut mailboxes: HashMap<i64, Mailbox> = HashMap::new();
            let mut inbox_by_account: HashMap<String, Option<Mailbox>> = HashMap::new();
            let mut archive_by_account: HashMap<String, Option<Mailbox>> = HashMap::new();
            let mut relocations = Vec::with_capacity(threads.len());
            type MoveGroup = (String, Vec<i64>, HashSet<i64>);
            let mut grouped: BTreeMap<(i64, i64), MoveGroup> = BTreeMap::new();

            for key in threads {
                let account_id = if let Some(cached) = mailboxes.get(&key.mailbox_id) {
                    cached.account_id.clone()
                } else if let Ok(loaded) = tx.mailbox(key.mailbox_id) {
                    let id = loaded.account_id.clone();
                    mailboxes.insert(key.mailbox_id, loaded);
                    id
                } else if let Some(id) = tx.thread_account_id(key.thread_id)? {
                    id
                } else {
                    relocations.push(ThreadRelocation {
                        mailbox_id: key.mailbox_id,
                        email_ids: Vec::new(),
                        target_mailbox_id: None,
                    });
                    continue;
                };

                let inbox = if let Some(cached) = inbox_by_account.get(&account_id) {
                    cached.clone()
                } else {
                    let loaded = tx.mailbox_by_role(&account_id, MailboxRole::Inbox)?;
                    inbox_by_account.insert(account_id.clone(), loaded.clone());
                    loaded
                };

                let archive = if let Some(cached) = archive_by_account.get(&account_id) {
                    cached.clone()
                } else {
                    let loaded = tx
                        .mailbox_by_role(&account_id, MailboxRole::Archive)?
                        .or(tx.mailbox_by_role(&account_id, MailboxRole::All)?);
                    archive_by_account.insert(account_id.clone(), loaded.clone());
                    loaded
                };

                let (Some(inbox), Some(target)) = (inbox, archive) else {
                    relocations.push(ThreadRelocation {
                        mailbox_id: key.mailbox_id,
                        email_ids: Vec::new(),
                        target_mailbox_id: None,
                    });
                    continue;
                };
                if target.id == inbox.id {
                    relocations.push(ThreadRelocation {
                        mailbox_id: inbox.id,
                        email_ids: Vec::new(),
                        target_mailbox_id: None,
                    });
                    continue;
                }

                let email_ids = tx.thread_email_ids(inbox.id, key.thread_id)?;
                if email_ids.is_empty() {
                    relocations.push(ThreadRelocation {
                        mailbox_id: inbox.id,
                        email_ids: Vec::new(),
                        target_mailbox_id: None,
                    });
                    continue;
                }

                relocations.push(ThreadRelocation {
                    mailbox_id: inbox.id,
                    email_ids: email_ids.clone(),
                    target_mailbox_id: Some(target.id),
                });
                let entry = grouped
                    .entry((inbox.id, target.id))
                    .or_insert_with(|| (account_id.clone(), Vec::new(), HashSet::new()));
                for email_id in email_ids {
                    if entry.2.insert(email_id) {
                        entry.1.push(email_id);
                    }
                }
            }

            let mut affected_accounts = BTreeSet::new();
            for ((from_id, target_id), (account_id, ids, _)) in grouped {
                let sources = tx.move_emails(&ids, from_id, Some(target_id))?;
                if sources.is_empty() {
                    continue;
                }
                operations::enqueue_relocation_tx(
                    tx,
                    &account_id,
                    sources,
                    Some(target_id),
                    not_before,
                )?;
                changed_mailboxes.insert(from_id);
                changed_mailboxes.insert(target_id);
                affected_accounts.insert(account_id);
            }
            Ok((relocations, changed_mailboxes, affected_accounts))
        })?;
        if !changed_mailboxes.is_empty() {
            self.events.mailboxes_changed(changed_mailboxes);
        }
        for account_id in affected_accounts {
            self.dispatch(&account_id, Command::DrainOperations);
        }
        Ok(relocations)
    }

    pub fn unmute_thread(&self, thread_id: i64) -> Result<()> {
        self.unmute_threads(&[thread_id])
    }

    pub fn unmute_threads(&self, thread_ids: &[i64]) -> Result<()> {
        if thread_ids.is_empty() {
            return Ok(());
        }
        let changed = self.store.set_threads_muted(thread_ids, false, None)?;
        if !changed.is_empty() {
            self.events.mailboxes_changed(changed);
        }
        Ok(())
    }

    pub fn get_burst_bundle(
        &self,
        account_id: &str,
        mailbox_id: i64,
        stream_key: &str,
        bundle_id: &str,
        category: Option<Category>,
        config: &mail_model::BurstBundleConfig,
    ) -> Result<Option<mail_model::InboxListItem>> {
        self.store.get_burst_bundle(
            account_id, mailbox_id, stream_key, bundle_id, category, config,
        )
    }

    pub fn set_sender_category(&self, sender: &str, category: Category) -> Result<()> {
        let mailbox_ids = self.store.set_sender_category(sender, category)?;
        self.events.mailboxes_changed(mailbox_ids);
        Ok(())
    }

    pub fn thread_emails(
        &self,
        thread_id: i64,
        context_mailbox_id: Option<i64>,
    ) -> Result<Vec<EmailSummary>> {
        self.store.thread_emails(thread_id, context_mailbox_id)
    }

    pub fn suggest_addresses(&self, query: &str, limit: u32) -> Result<Vec<Address>> {
        self.store.suggest_addresses(query, limit)
    }

    pub fn search(&self, query: &str, limit: u32, mailbox_ids: &[i64]) -> Result<Vec<SearchHit>> {
        self.store.search(query, limit, mailbox_ids)
    }

    pub async fn search_remote(
        &self,
        query: &str,
        limit: u32,
        mailbox_ids: &[i64],
    ) -> Result<RemoteSearchResult> {
        let parsed = ParsedSearchQuery::parse(query);
        if parsed.is_empty() || limit == 0 {
            return Ok(RemoteSearchResult {
                hits: Vec::new(),
                fetched_count: 0,
                failed_accounts: Vec::new(),
            });
        }
        let targets: Vec<(String, String)> = if mailbox_ids.is_empty() {
            self.accounts()
                .values()
                .map(|handle| (handle.account.id.clone(), handle.account.email.clone()))
                .collect()
        } else {
            let store = self.store.clone();
            let mailbox_ids_vec = mailbox_ids.to_vec();
            let account_ids = run_blocking(move || {
                let mut account_ids = std::collections::HashSet::new();
                for mailbox_id in mailbox_ids_vec {
                    if let Ok(mailbox) = store.mailbox(mailbox_id) {
                        account_ids.insert(mailbox.account_id);
                    }
                }
                Ok(account_ids)
            })
            .await?;
            self.accounts()
                .values()
                .filter(|handle| account_ids.contains(&handle.account.id))
                .map(|handle| (handle.account.id.clone(), handle.account.email.clone()))
                .collect()
        };

        let mut receivers = Vec::with_capacity(targets.len());
        for (account_id, email) in targets {
            let rx_result = {
                let accounts = self.accounts();
                accounts.get(&account_id).map(|handle| {
                    let (tx, rx) = oneshot::channel();
                    let sent = handle
                        .commands
                        .send(Command::SearchRemote {
                            query: query.to_owned(),
                            mailbox_ids: mailbox_ids.to_vec(),
                            max_total: limit as usize,
                            reply: tx,
                        })
                        .is_ok();
                    (sent, rx)
                })
            };
            receivers.push((email, rx_result));
        }

        let mut fetched_count: u32 = 0;
        let mut failed_accounts = Vec::new();
        for (email, rx_result) in receivers {
            match rx_result {
                Some((true, rx)) => match rx.await {
                    Ok(Ok(count)) => fetched_count = fetched_count.saturating_add(count),
                    Ok(Err(_)) | Err(_) => failed_accounts.push(email),
                },
                _ => failed_accounts.push(email),
            }
        }

        let store = self.store.clone();
        let query = query.to_owned();
        let mailbox_ids = mailbox_ids.to_vec();
        let hits = run_blocking(move || store.search(&query, limit, &mailbox_ids)).await?;
        Ok(RemoteSearchResult {
            hits,
            fetched_count,
            failed_accounts,
        })
    }

    pub async fn body(&self, email_id: i64) -> Result<RenderedBody> {
        let store = self.store.clone();
        if let Some(body) = run_blocking(move || store.body(email_id)).await? {
            self.record_body_touch(email_id, now_millis());
            return Ok(body);
        }
        enum BodyFlight<'a> {
            Joined(InFlightBodyRx),
            Leader(BodyFlightGuard<'a>),
        }
        let flight = {
            let mut in_flight = self
                .in_flight_bodies
                .lock()
                .unwrap_or_else(|poisoned| poisoned.into_inner());
            if let Some(rx) = in_flight.get(&email_id).cloned() {
                BodyFlight::Joined(rx)
            } else {
                let (tx, rx) = tokio::sync::watch::channel(None);
                in_flight.insert(email_id, rx);
                BodyFlight::Leader(BodyFlightGuard {
                    map: &self.in_flight_bodies,
                    email_id,
                    tx: Some(tx),
                })
            }
        };
        let guard = match flight {
            BodyFlight::Joined(mut rx) => {
                let _ = rx.wait_for(Option::is_some).await;
                return rx.borrow().clone().unwrap_or(Err(Error::Cancelled));
            }
            BodyFlight::Leader(guard) => guard,
        };
        let store = self.store.clone();
        let account_id = match run_blocking(move || store.account_of_email(email_id)).await {
            Ok(id) => id,
            Err(err) => return guard.finish(Err(err)),
        };
        let direct_target = {
            let accounts = self.accounts();
            accounts.get(&account_id).and_then(|handle| {
                let busy = handle.heartbeat.load(Ordering::SeqCst) != 0;
                if busy {
                    Some((
                        handle.account.clone(),
                        handle.secret.clone(),
                        handle.tokens.clone(),
                    ))
                } else {
                    None
                }
            })
        };
        let result = match direct_target {
            // Priority fast-path: worker is currently occupied by sync/operations/prefetch,
            // so fetch this body on a dedicated short-timeout connection instead of queueing.
            Some((account, secret, tokens)) => {
                Worker::fetch_body_direct(
                    &account,
                    &secret,
                    &tokens,
                    &self.store,
                    &self.events,
                    email_id,
                )
                .await
            }
            None => {
                self.request(&account_id, |reply| Command::FetchBody { email_id, reply })
                    .await
            }
        };
        guard.finish(result)
    }

    pub fn body_cache_stats(&self) -> Result<mail_model::BodyCacheStats> {
        self.store.body_cache_stats()
    }

    pub fn evict_bodies(
        &self,
        max_bytes: Option<u64>,
        max_age_ms: Option<i64>,
        preserve_flagged_and_unread: bool,
    ) -> Result<u64> {
        self.flush_pending_body_touches();
        self.store
            .evict_bodies(max_bytes, max_age_ms, preserve_flagged_and_unread)
    }

    pub fn clear_all_bodies(&self) -> Result<u64> {
        self.store.clear_all_bodies()
    }

    pub fn compact_database(&self) -> Result<u64> {
        self.store.compact_database()
    }

    pub async fn save_attachment(
        &self,
        email_id: i64,
        index: u32,
        directory: PathBuf,
    ) -> Result<String> {
        enum AttachmentLookup {
            Cached(String),
            FetchForAccount(String),
        }
        let store = self.store.clone();
        let dir_for_lookup = directory.clone();
        let lookup = run_blocking(move || {
            let subdir = format!("{email_id}-{index}");
            if let Some(cached) = find_cached_contained_file(&dir_for_lookup, &subdir) {
                return Ok(AttachmentLookup::Cached(cached));
            }
            Ok(AttachmentLookup::FetchForAccount(
                store.account_of_email(email_id)?,
            ))
        })
        .await?;
        let account_id = match lookup {
            AttachmentLookup::Cached(cached) => return Ok(cached),
            AttachmentLookup::FetchForAccount(account_id) => account_id,
        };
        self.request(&account_id, |reply| Command::SaveAttachment {
            email_id,
            index,
            directory,
            reply,
        })
        .await
    }

    pub async fn save_attachments(
        &self,
        email_id: i64,
        indices: Vec<u32>,
        directory: PathBuf,
    ) -> Result<Vec<Result<String>>> {
        if indices.is_empty() {
            return Ok(Vec::new());
        }
        enum AttachmentBatchLookup {
            AllCached(HashMap<u32, String>),
            Fetch {
                account_id: String,
                cached: HashMap<u32, String>,
                uncached: Vec<u32>,
            },
        }
        let mut seen = HashSet::with_capacity(indices.len());
        let mut unique_indices = Vec::with_capacity(indices.len());
        for &index in &indices {
            if seen.insert(index) {
                unique_indices.push(index);
            }
        }
        let store = self.store.clone();
        let dir_for_lookup = directory.clone();
        let lookup = run_blocking(move || {
            let mut cached = HashMap::new();
            let mut uncached = Vec::new();
            for index in unique_indices {
                let subdir = format!("{email_id}-{index}");
                if let Some(path) = find_cached_contained_file(&dir_for_lookup, &subdir) {
                    cached.insert(index, path);
                } else {
                    uncached.push(index);
                }
            }
            if uncached.is_empty() {
                return Ok(AttachmentBatchLookup::AllCached(cached));
            }
            let account_id = store.account_of_email(email_id)?;
            Ok(AttachmentBatchLookup::Fetch {
                account_id,
                cached,
                uncached,
            })
        })
        .await?;
        match lookup {
            AttachmentBatchLookup::AllCached(cached) => Ok(indices
                .into_iter()
                .map(|index| cached.get(&index).cloned().ok_or(Error::NotFound))
                .collect()),
            AttachmentBatchLookup::Fetch {
                account_id,
                cached,
                uncached,
            } => {
                let requested = uncached.clone();
                let fetched = self
                    .request(&account_id, |reply| Command::SaveAttachments {
                        email_id,
                        indices: uncached,
                        directory,
                        skip_cache_check: true,
                        reply,
                    })
                    .await?;
                let fetched_map: HashMap<u32, Result<String>> =
                    requested.into_iter().zip(fetched).collect();
                Ok(indices
                    .into_iter()
                    .map(|index| {
                        if let Some(path) = cached.get(&index) {
                            Ok(path.clone())
                        } else {
                            fetched_map
                                .get(&index)
                                .cloned()
                                .unwrap_or(Err(Error::NotFound))
                        }
                    })
                    .collect())
            }
        }
    }

    pub async fn save_source(&self, email_id: i64, directory: PathBuf) -> Result<String> {
        enum SourceLookup {
            Cached(String),
            FetchForAccount(String),
        }
        let store = self.store.clone();
        let dir_for_lookup = directory.clone();
        let lookup = run_blocking(move || {
            let subdir = format!("{email_id}-source");
            if let Some(cached) = find_cached_contained_file(&dir_for_lookup, &subdir) {
                return Ok(SourceLookup::Cached(cached));
            }
            Ok(SourceLookup::FetchForAccount(
                store.account_of_email(email_id)?,
            ))
        })
        .await?;
        let account_id = match lookup {
            SourceLookup::Cached(cached) => return Ok(cached),
            SourceLookup::FetchForAccount(account_id) => account_id,
        };
        self.request(&account_id, |reply| Command::SaveSource {
            email_id,
            directory,
            reply,
        })
        .await
    }

    pub fn set_keywords(
        &self,
        email_ids: &[i64],
        add: &[Keyword],
        remove: &[Keyword],
    ) -> Result<()> {
        self.set_keywords_for_emails(email_ids, add, remove)?;
        Ok(())
    }

    fn set_keywords_for_emails(
        &self,
        email_ids: &[i64],
        add: &[Keyword],
        remove: &[Keyword],
    ) -> Result<Vec<i64>> {
        if email_ids.is_empty() {
            return Ok(Vec::new());
        }
        let mut seen_ids = HashSet::with_capacity(email_ids.len());
        let mut unique_ids = Vec::with_capacity(email_ids.len());
        for &email_id in email_ids {
            if seen_ids.insert(email_id) {
                unique_ids.push(email_id);
            }
        }
        let accounts = self.store.accounts_of_emails(&unique_ids)?;
        let mut by_account: BTreeMap<String, Vec<i64>> = BTreeMap::new();
        for email_id in unique_ids {
            let account_id = accounts.get(&email_id).ok_or(Error::NotFound)?.clone();
            by_account.entry(account_id).or_default().push(email_id);
        }
        if add.is_empty() && remove.is_empty() {
            return Ok(Vec::new());
        }
        let (changed_mailboxes, changed_email_ids, changed_accounts) =
            self.store.write_tx(|tx| {
                let mut changed = BTreeSet::new();
                let mut changed_ids = Vec::new();
                let mut changed_accounts = Vec::new();
                for (account_id, ids) in &by_account {
                    let (mailboxes, emails) =
                        tx.set_keywords_returning_changed(ids, add, remove)?;
                    if emails.is_empty() {
                        continue;
                    }
                    changed.extend(mailboxes);
                    operations::enqueue_keywords_tx(
                        tx,
                        account_id,
                        emails.clone(),
                        add.to_vec(),
                        remove.to_vec(),
                    )?;
                    changed_ids.extend(emails);
                    changed_accounts.push(account_id.clone());
                }
                Ok((changed, changed_ids, changed_accounts))
            })?;
        if !changed_mailboxes.is_empty() {
            self.events.mailboxes_changed(changed_mailboxes);
        }
        for account_id in changed_accounts {
            self.dispatch(&account_id, Command::DrainOperations);
        }
        Ok(changed_email_ids)
    }

    pub fn set_reminder_with_kind(
        &self,
        email_id: i64,
        remind_at: i64,
        kind: mail_model::ReminderKind,
    ) -> Result<()> {
        let changed = self
            .store
            .set_reminder_with_kind(email_id, remind_at, kind)?;
        self.events.mailboxes_changed(changed);
        Ok(())
    }

    pub fn clear_thread_reminders(&self, thread_id: i64) -> Result<Vec<i64>> {
        let (email_ids, changed) = self.store.clear_thread_reminders(thread_id)?;
        self.events.mailboxes_changed(changed);
        Ok(email_ids)
    }

    pub fn surface_due_reminders(&self) -> Result<Vec<i64>> {
        let (email_ids, snooze_email_ids, changed) =
            self.store.surface_due_reminders_split(now_millis())?;
        if email_ids.is_empty() {
            return Ok(email_ids);
        }
        self.events.mailboxes_changed(changed);
        if !snooze_email_ids.is_empty() {
            self.set_keywords(&snooze_email_ids, &[], &[Keyword::Seen])?;
        }
        Ok(email_ids)
    }

    pub fn surface_due_reminder_details(&self) -> Result<Vec<mail_model::DueReminder>> {
        let (due_reminders, snooze_email_ids, changed) = self
            .store
            .surface_due_reminders_with_details(now_millis())?;
        if !changed.is_empty() {
            self.events.mailboxes_changed(changed);
        }
        if !snooze_email_ids.is_empty() {
            self.set_keywords(&snooze_email_ids, &[], &[Keyword::Seen])?;
        }
        Ok(due_reminders)
    }

    pub fn acknowledge_reminder_notifications(&self, email_ids: &[i64]) -> Result<()> {
        self.store
            .acknowledge_reminder_notifications(email_ids, now_millis())
    }

    pub fn next_reminder_at(&self) -> Result<Option<i64>> {
        self.store.next_reminder_at()
    }

    pub fn thread_reminder_with_kind(
        &self,
        mailbox_id: i64,
        thread_id: i64,
    ) -> Result<(Option<i64>, bool, Option<mail_model::ReminderKind>)> {
        self.store.thread_reminder_with_kind(mailbox_id, thread_id)
    }

    pub fn thread_category(&self, mailbox_id: i64, thread_id: i64) -> Result<Option<Category>> {
        self.store.thread_category(mailbox_id, thread_id)
    }

    pub fn pending_reminders(&self) -> Result<Vec<i64>> {
        self.store.pending_reminders()
    }

    pub fn pending_reminder_count(&self) -> Result<u32> {
        self.store.pending_reminder_count()
    }

    pub fn list_templates(
        &self,
        account_id: Option<&str>,
    ) -> Result<Vec<mail_model::EmailTemplate>> {
        self.store.list_templates(account_id)
    }

    pub fn create_template(
        &self,
        title: &str,
        subject: Option<&str>,
        body: &str,
        account_id: Option<&str>,
    ) -> Result<mail_model::EmailTemplate> {
        self.store
            .create_template(title, subject, body, account_id, now_millis())
    }

    pub fn update_template(
        &self,
        id: i64,
        title: &str,
        subject: Option<&str>,
        body: &str,
        account_id: Option<&str>,
    ) -> Result<mail_model::EmailTemplate> {
        self.store
            .update_template(id, title, subject, body, account_id, now_millis())
    }

    pub fn delete_template(&self, id: i64) -> Result<bool> {
        self.store.delete_template(id)
    }

    pub fn increment_template_usage(&self, id: i64) -> Result<mail_model::EmailTemplate> {
        self.store.increment_template_usage(id, now_millis())
    }

    pub fn list_inbox_rules(&self, account_id: Option<&str>) -> Result<Vec<mail_model::InboxRule>> {
        self.store.list_inbox_rules(account_id)
    }

    pub fn create_inbox_rule(
        &self,
        input: &mail_model::InboxRuleInput,
    ) -> Result<mail_model::InboxRule> {
        self.store.create_inbox_rule(input, now_millis())
    }

    pub fn update_inbox_rule(
        &self,
        id: i64,
        input: &mail_model::InboxRuleInput,
    ) -> Result<mail_model::InboxRule> {
        self.store.update_inbox_rule(id, input, now_millis())
    }

    pub fn set_inbox_rule_enabled(&self, id: i64, enabled: bool) -> Result<mail_model::InboxRule> {
        self.store.set_inbox_rule_enabled(id, enabled, now_millis())
    }

    pub fn reorder_inbox_rules(&self, ordered_ids: &[i64]) -> Result<Vec<mail_model::InboxRule>> {
        self.store.reorder_inbox_rules(ordered_ids, now_millis())
    }

    pub fn delete_inbox_rule(&self, id: i64) -> Result<bool> {
        self.store.delete_inbox_rule(id)
    }

    pub fn run_inbox_rule(&self, rule_id: i64) -> Result<mail_model::InboxRuleRunResult> {
        let Some(rule) = self.store.get_inbox_rule(rule_id)? else {
            return Err(Error::NotFound);
        };
        let account_scope = rule.account_id.clone();
        let (result, changed_mailboxes, affected_accounts) =
            inbox_rules::execute_rules_on_existing_inboxes(
                &self.store,
                &[rule],
                account_scope.as_deref(),
            )?;
        if !changed_mailboxes.is_empty() {
            self.events.mailboxes_changed(changed_mailboxes);
        }
        for account_id in affected_accounts {
            self.dispatch(&account_id, Command::DrainOperations);
        }
        Ok(result)
    }

    pub fn run_all_inbox_rules(&self) -> Result<mail_model::InboxRuleRunResult> {
        let rules = self.store.list_enabled_inbox_rules(None)?;
        if rules.is_empty() {
            return Ok(mail_model::InboxRuleRunResult::default());
        }
        let (result, changed_mailboxes, affected_accounts) =
            inbox_rules::execute_rules_on_existing_inboxes(&self.store, &rules, None)?;
        if !changed_mailboxes.is_empty() {
            self.events.mailboxes_changed(changed_mailboxes);
        }
        for account_id in affected_accounts {
            self.dispatch(&account_id, Command::DrainOperations);
        }
        Ok(result)
    }

    pub fn undo_inbox_rule_run(&self, entries: &[mail_model::InboxRuleUndoEntry]) -> Result<u32> {
        let (reverted, changed_mailboxes, affected_accounts) =
            inbox_rules::undo_inbox_rule_entries(&self.store, entries)?;
        if !changed_mailboxes.is_empty() {
            self.events.mailboxes_changed(changed_mailboxes);
        }
        for account_id in affected_accounts {
            self.dispatch(&account_id, Command::DrainOperations);
        }
        Ok(reverted)
    }

    pub fn list_stream_rules(&self, account_id: Option<&str>) -> Result<Vec<StreamRule>> {
        self.store.list_stream_rules(account_id)
    }

    pub fn set_stream_rule(
        &self,
        account_id: Option<&str>,
        scope_kind: StreamScopeKind,
        scope_value: &str,
        delivery_mode: DeliveryMode,
    ) -> Result<StreamRule> {
        self.store.set_stream_rule(
            account_id,
            scope_kind,
            scope_value,
            delivery_mode,
            now_millis(),
        )
    }

    pub fn delete_stream_rule(&self, rule_id: i64) -> Result<bool> {
        self.store.delete_stream_rule(rule_id)
    }

    pub fn list_blocked_senders(&self, account_id: Option<&str>) -> Result<Vec<StreamRule>> {
        self.store.list_blocked_senders(account_id)
    }

    pub fn block_sender(&self, account_id: Option<&str>, sender_email: &str) -> Result<StreamRule> {
        self.store
            .block_sender(account_id, sender_email, now_millis())
    }

    pub fn unblock_sender(&self, account_id: Option<&str>, sender_email: &str) -> Result<bool> {
        self.store.unblock_sender(account_id, sender_email)
    }

    pub fn set_thread_keywords(
        &self,
        mailbox_id: i64,
        thread_id: i64,
        add: &[Keyword],
        remove: &[Keyword],
    ) -> Result<()> {
        self.set_keywords(
            &self.store.thread_email_ids(mailbox_id, thread_id)?,
            add,
            remove,
        )
    }

    pub fn set_threads_keywords(
        &self,
        threads: &[ThreadKey],
        add: &[Keyword],
        remove: &[Keyword],
    ) -> Result<Vec<i64>> {
        if threads.is_empty() || (add.is_empty() && remove.is_empty()) {
            return Ok(Vec::new());
        }
        let refs: Vec<ThreadRef> = threads
            .iter()
            .map(|key| ThreadRef {
                mailbox_id: key.mailbox_id,
                thread_id: key.thread_id,
            })
            .collect();
        let all_email_ids: Vec<i64> = self
            .store
            .threads_email_ids(&refs)?
            .into_iter()
            .flatten()
            .collect();
        self.set_keywords_for_emails(&all_email_ids, add, remove)
    }

    pub fn move_thread(
        &self,
        mailbox_id: i64,
        thread_id: i64,
        destination: Destination,
        hold: Duration,
    ) -> Result<Relocation> {
        self.move_emails(
            &self.store.thread_email_ids(mailbox_id, thread_id)?,
            mailbox_id,
            destination,
            hold,
        )
    }

    pub fn move_threads(
        &self,
        threads: &[ThreadKey],
        destination: Destination,
        hold: Duration,
    ) -> Result<Vec<ThreadRelocation>> {
        if threads.is_empty() {
            return Ok(Vec::new());
        }
        let refs: Vec<ThreadRef> = threads
            .iter()
            .map(|key| ThreadRef {
                mailbox_id: key.mailbox_id,
                thread_id: key.thread_id,
            })
            .collect();
        let thread_emails = self.store.threads_email_ids(&refs)?;
        let moves: Vec<EmailMove> = threads
            .iter()
            .zip(thread_emails)
            .map(|(thread, email_ids)| EmailMove {
                email_ids,
                from_mailbox_id: thread.mailbox_id,
                destination,
            })
            .collect();
        let relocations = self.move_emails_batch(&moves, hold)?;
        Ok(threads
            .iter()
            .zip(relocations)
            .map(|(key, relocation)| ThreadRelocation {
                mailbox_id: key.mailbox_id,
                email_ids: relocation.email_ids,
                target_mailbox_id: relocation.target_mailbox_id,
            })
            .collect())
    }

    pub fn move_emails(
        &self,
        email_ids: &[i64],
        from_mailbox_id: i64,
        destination: Destination,
        hold: Duration,
    ) -> Result<Relocation> {
        let mut relocations = self.move_emails_batch(
            &[EmailMove {
                email_ids: email_ids.to_vec(),
                from_mailbox_id,
                destination,
            }],
            hold,
        )?;
        Ok(relocations
            .pop()
            .expect("move_emails_batch returns one relocation per input move"))
    }

    pub fn move_emails_batch(
        &self,
        moves: &[EmailMove],
        hold: Duration,
    ) -> Result<Vec<Relocation>> {
        if moves.is_empty() {
            return Ok(Vec::new());
        }
        let not_before = now_millis() + hold.as_millis() as i64;
        let (relocations, changed_mailboxes, affected_accounts) = self.store.write_tx(|tx| {
            let mut mailboxes: HashMap<i64, Mailbox> = HashMap::new();
            let mut resolved_targets: HashMap<(i64, Destination), Option<i64>> = HashMap::new();
            let mut relocations = Vec::with_capacity(moves.len());
            type MoveGroup = (String, Vec<i64>, HashSet<i64>);
            let mut grouped: BTreeMap<(i64, Option<i64>), MoveGroup> = BTreeMap::new();

            for item in moves {
                let from = if let Some(cached) = mailboxes.get(&item.from_mailbox_id) {
                    cached.clone()
                } else {
                    let loaded = tx.mailbox(item.from_mailbox_id)?;
                    mailboxes.insert(item.from_mailbox_id, loaded.clone());
                    loaded
                };
                let target =
                    if let Some(&cached) = resolved_targets.get(&(from.id, item.destination)) {
                        cached
                    } else {
                        let resolved = Self::resolve_tx(tx, &from, item.destination)?;
                        resolved_targets.insert((from.id, item.destination), resolved);
                        resolved
                    };
                relocations.push(Relocation {
                    email_ids: item.email_ids.clone(),
                    target_mailbox_id: target,
                });
                if item.email_ids.is_empty() || target == Some(from.id) {
                    continue;
                }
                let entry = grouped
                    .entry((from.id, target))
                    .or_insert_with(|| (from.account_id.clone(), Vec::new(), HashSet::new()));
                for &email_id in &item.email_ids {
                    if entry.2.insert(email_id) {
                        entry.1.push(email_id);
                    }
                }
            }

            let mut changed_mailboxes = BTreeSet::new();
            let mut affected_accounts = BTreeSet::new();
            for ((from_id, target), (account_id, ids, _)) in grouped {
                let sources = tx.move_emails(&ids, from_id, target)?;
                if sources.is_empty() {
                    continue;
                }
                operations::enqueue_relocation_tx(tx, &account_id, sources, target, not_before)?;
                changed_mailboxes.insert(from_id);
                if let Some(target_id) = target {
                    changed_mailboxes.insert(target_id);
                    let target_is_inbox = if let Some(cached) = mailboxes.get(&target_id) {
                        cached.role == Some(MailboxRole::Inbox)
                    } else if let Ok(loaded) = tx.mailbox(target_id) {
                        let is_inbox = loaded.role == Some(MailboxRole::Inbox);
                        mailboxes.insert(target_id, loaded);
                        is_inbox
                    } else {
                        false
                    };
                    if target_is_inbox {
                        changed_mailboxes.extend(tx.unmute_threads_for_emails(&ids)?);
                    }
                }
                affected_accounts.insert(account_id);
            }
            Ok((relocations, changed_mailboxes, affected_accounts))
        })?;
        if !changed_mailboxes.is_empty() {
            self.events.mailboxes_changed(changed_mailboxes);
        }
        for account_id in affected_accounts {
            self.dispatch(&account_id, Command::DrainOperations);
        }
        Ok(relocations)
    }

    pub fn empty_mailbox(&self, mailbox_id: i64) -> Result<()> {
        let account_id = self.store.write_tx(|tx| {
            let mailbox = tx.mailbox(mailbox_id)?;
            if !matches!(mailbox.role, Some(MailboxRole::Trash | MailboxRole::Junk)) {
                return Err(Error::InvalidInput(
                    "only trash or junk mailboxes can be emptied".into(),
                ));
            }
            tx.clear_mailbox(mailbox_id)?;
            operations::enqueue_empty_mailbox_tx(tx, &mailbox.account_id, mailbox_id)?;
            Ok(mailbox.account_id)
        })?;
        self.events.mailboxes_changed(std::iter::once(mailbox_id));
        self.dispatch(&account_id, Command::DrainOperations);
        Ok(())
    }

    fn resolve_tx(
        tx: &mut WriteTx<'_>,
        from: &Mailbox,
        destination: Destination,
    ) -> Result<Option<i64>> {
        Ok(match destination {
            Destination::Mailbox(mailbox_id) => {
                let target = tx.mailbox(mailbox_id)?;
                if target.account_id != from.account_id {
                    return Err(Error::InvalidInput(
                        "destination mailbox belongs to a different account".into(),
                    ));
                }
                Some(target.id)
            }
            Destination::Inbox => Some(
                tx.mailbox_by_role(&from.account_id, MailboxRole::Inbox)?
                    .ok_or_else(|| Error::InvalidInput("no inbox".into()))?
                    .id,
            ),
            Destination::Junk => Some(
                tx.mailbox_by_role(&from.account_id, MailboxRole::Junk)?
                    .ok_or_else(|| Error::InvalidInput("no junk mailbox".into()))?
                    .id,
            ),
            Destination::Archive => {
                let target = match tx
                    .mailbox_by_role(&from.account_id, MailboxRole::Archive)?
                    .or(tx.mailbox_by_role(&from.account_id, MailboxRole::All)?)
                {
                    Some(mailbox) => mailbox,
                    None => tx.ensure_archive_mailbox(&from.account_id)?,
                };
                Some(target.id)
            }
            Destination::Trash
                if matches!(from.role, Some(MailboxRole::Trash | MailboxRole::Junk)) =>
            {
                return Err(Error::InvalidInput(
                    "cannot move to trash from trash or junk; use permanent delete".into(),
                ));
            }
            Destination::Trash => Some(
                tx.mailbox_by_role(&from.account_id, MailboxRole::Trash)?
                    .ok_or_else(|| {
                        Error::InvalidInput("no trash mailbox; use permanent delete".into())
                    })?
                    .id,
            ),
            Destination::PermanentDelete => None,
        })
    }

    pub fn send(&self, draft: Draft) -> Result<()> {
        self.queue_send(draft, true, None, None)?;
        Ok(())
    }

    pub fn schedule_send(&self, draft: Draft, scheduled_at: i64) -> Result<i64> {
        if scheduled_at <= now_millis() {
            return Err(Error::InvalidInput(
                "scheduled time must be in the future".into(),
            ));
        }
        self.queue_send(draft, true, Some(scheduled_at), None)
    }

    pub fn commit_outbox_edit_send(&self, op_id: i64, draft: Draft) -> Result<()> {
        self.queue_send(draft, true, None, Some(op_id))?;
        Ok(())
    }

    pub fn commit_outbox_edit_schedule_send(
        &self,
        op_id: i64,
        draft: Draft,
        scheduled_at: i64,
    ) -> Result<i64> {
        if scheduled_at <= now_millis() {
            return Err(Error::InvalidInput(
                "scheduled time must be in the future".into(),
            ));
        }
        self.queue_send(draft, true, Some(scheduled_at), Some(op_id))
    }

    fn queue_send(
        &self,
        draft: Draft,
        remember_recipients: bool,
        scheduled_at: Option<i64>,
        replace_outbox_op_id: Option<i64>,
    ) -> Result<i64> {
        if draft.to.is_empty() && draft.cc.is_empty() && draft.bcc.is_empty() {
            return Err(Error::InvalidInput("no recipient".into()));
        }
        if let Some(follow_up_at) = draft.follow_up_at {
            if let Some(scheduled) = scheduled_at {
                if follow_up_at <= scheduled {
                    return Err(Error::InvalidInput(
                        "follow-up time must be after scheduled send time".into(),
                    ));
                }
            } else if follow_up_at <= now_millis() {
                return Err(Error::InvalidInput(
                    "follow-up time must be in the future".into(),
                ));
            }
        }
        let built = self.build(&draft, false)?;
        operations::cancel_waiting_drafts(&self.store, &draft.account_id, draft.draft_email_id)?;
        let op_id = operations::enqueue_send_replacing(
            &self.store,
            &draft.account_id,
            built.raw.as_bytes(),
            built.envelope_from,
            built.recipients,
            draft.subject.clone(),
            operations::SendState::Queued,
            scheduled_at,
            Some(built.message_id),
            draft.follow_up_at,
            replace_outbox_op_id,
        )?;
        if let Some(email_id) = draft.in_reply_to_email_id {
            self.set_keywords(&[email_id], &[Keyword::Answered], &[])?;
            if let Some(thread_id) = self.store.email_thread_id(email_id)?
                && self.store.thread_is_muted(thread_id)?
            {
                self.unmute_thread(thread_id)?;
            }
        }
        if let Some(email_id) = draft.draft_email_id {
            self.drop_draft(&draft.account_id, email_id)?;
        }
        let recipients: Vec<Address> = draft
            .to
            .iter()
            .chain(&draft.cc)
            .chain(&draft.bcc)
            .cloned()
            .collect();
        if remember_recipients {
            self.store.record_sent(&recipients, now_millis())?;
        }
        self.notify_outbox_changed(draft.account_id.clone());
        self.dispatch(&draft.account_id, Command::DrainOperations);
        Ok(op_id)
    }

    fn load_mutable_outbox_operation(&self, op_id: i64) -> Result<OutboxOperation> {
        let Some(existing) = self.store.outbox_operation(op_id)? else {
            return Err(Error::NotFound);
        };
        if existing.in_flight {
            return Err(Error::InvalidInput("send is currently in progress".into()));
        }
        if existing.edit_paused {
            return Err(Error::InvalidInput(
                "message is currently being edited".into(),
            ));
        }
        Ok(existing)
    }

    fn require_outbox_transition<T>(value: Option<T>) -> Result<T> {
        value.ok_or_else(|| Error::InvalidInput("send is currently in progress".into()))
    }

    fn notify_outbox_changed(&self, account_id: String) {
        emit_outbox_changed(
            &self.events,
            Some(account_id),
            self.store.failed_send_count(None).unwrap_or(0),
        );
    }

    pub fn list_outbox(&self, account_id: Option<&str>) -> Result<Vec<OutboxMessage>> {
        let rows = self.store.list_outbox_operations(account_id)?;
        Ok(rows
            .into_iter()
            .map(|op| parse_outbox_message(&self.store, op))
            .collect())
    }

    pub fn reschedule_outbox_message(&self, op_id: i64, scheduled_at: i64) -> Result<()> {
        if scheduled_at <= now_millis() {
            return Err(Error::InvalidInput(
                "scheduled time must be in the future".into(),
            ));
        }
        let existing = self.load_mutable_outbox_operation(op_id)?;
        if existing.failed {
            return Err(Error::InvalidInput(
                "failed sends cannot be rescheduled".into(),
            ));
        }
        if let Ok(Operation::Send {
            follow_up_at: Some(follow_up_at),
            ..
        }) = serde_json::from_str::<Operation>(&existing.payload)
            && follow_up_at <= scheduled_at
        {
            return Err(Error::InvalidInput(
                "follow-up time must be after scheduled send time".into(),
            ));
        }
        let account_id = Self::require_outbox_transition(
            self.store
                .reschedule_outbox_operation(op_id, scheduled_at)?,
        )?;
        self.notify_outbox_changed(account_id.clone());
        self.dispatch(&account_id, Command::DrainOperations);
        Ok(())
    }

    pub fn cancel_scheduled_send(&self, op_id: i64, attachment_directory: &Path) -> Result<()> {
        let existing = self.load_mutable_outbox_operation(op_id)?;
        if self
            .store
            .mailbox_by_role(&existing.account_id, MailboxRole::Drafts)?
            .is_none()
        {
            return Err(Error::InvalidInput("no drafts mailbox".into()));
        }
        let (deleted, raw_blob) =
            Self::require_outbox_transition(self.store.take_outbox_operation_with_blob(op_id)?)?;
        let draft = reconstruct_draft_from_outbox(&deleted, raw_blob, attachment_directory)?;
        let temp_attachments: Vec<String> =
            draft.attachments.iter().map(|a| a.path.clone()).collect();
        let save_result = self.save_draft(draft);
        for path in temp_attachments {
            let _ = std::fs::remove_file(path);
        }
        self.notify_outbox_changed(deleted.account_id);
        save_result
    }

    pub fn next_scheduled_send_at(&self) -> Result<Option<i64>> {
        self.store.next_scheduled_send_at()
    }

    pub async fn drain_due_sends(&self, budget: Duration) -> Result<()> {
        let replies: Vec<oneshot::Receiver<()>> = self
            .accounts()
            .values()
            .filter_map(|handle| {
                let (reply, receiver) = oneshot::channel();
                handle
                    .commands
                    .send(Command::DrainOperationsSync { reply })
                    .ok()
                    .map(|_| receiver)
            })
            .collect();
        let _ = tokio::time::timeout(budget, async {
            for reply in replies {
                let _ = reply.await;
            }
        })
        .await;
        if !self.foreground.load(Ordering::SeqCst) {
            for handle in self.accounts().values() {
                let _ = handle.commands.send(Command::Disconnect);
            }
        }
        Ok(())
    }

    pub fn retry_outbox_message(&self, op_id: i64) -> Result<()> {
        self.load_mutable_outbox_operation(op_id)?;
        let account_id =
            Self::require_outbox_transition(self.store.retry_outbox_operation(op_id, None)?)?;
        self.notify_outbox_changed(account_id.clone());
        self.dispatch(&account_id, Command::DrainOperations);
        Ok(())
    }

    pub fn retry_outbox_messages(&self, op_ids: &[i64]) -> Result<()> {
        if op_ids.is_empty() {
            return Ok(());
        }
        let affected_accounts = self.store.retry_outbox_operations(op_ids)?;
        if affected_accounts.is_empty() {
            for &op_id in op_ids {
                self.load_mutable_outbox_operation(op_id)?;
            }
            return Err(Error::InvalidInput("send is currently in progress".into()));
        }
        let mut seen = std::collections::HashSet::new();
        let mut distinct_accounts = Vec::new();
        for account_id in affected_accounts {
            if seen.insert(account_id.clone()) {
                distinct_accounts.push(account_id);
            }
        }
        let event_account = if distinct_accounts.len() == 1 {
            Some(distinct_accounts[0].clone())
        } else {
            None
        };
        emit_outbox_changed(
            &self.events,
            event_account,
            self.store.failed_send_count(None).unwrap_or(0),
        );
        for account_id in &distinct_accounts {
            self.dispatch(account_id, Command::DrainOperations);
        }
        Ok(())
    }

    pub fn cancel_outbox_message(&self, op_id: i64) -> Result<()> {
        self.load_mutable_outbox_operation(op_id)?;
        let deleted = Self::require_outbox_transition(self.store.delete_outbox_operation(op_id)?)?;
        self.notify_outbox_changed(deleted.account_id);
        Ok(())
    }

    pub fn edit_outbox_message(&self, op_id: i64, attachment_directory: &Path) -> Result<Draft> {
        self.load_mutable_outbox_operation(op_id)?;
        let (paused, raw_blob) =
            Self::require_outbox_transition(self.store.pause_outbox_operation_with_blob(op_id)?)?;
        let draft = match reconstruct_draft_from_outbox(&paused, raw_blob, attachment_directory) {
            Ok(draft) => draft,
            Err(error) => {
                let _ = self
                    .store
                    .release_outbox_edit_operation(op_id, now_millis());
                return Err(error);
            }
        };
        self.notify_outbox_changed(paused.account_id);
        Ok(draft)
    }

    pub fn release_outbox_edit(&self, op_id: i64) -> Result<()> {
        let Some(outcome) = self
            .store
            .release_outbox_edit_operation(op_id, now_millis())?
        else {
            return Ok(());
        };
        self.notify_outbox_changed(outcome.account_id.clone());
        if outcome.should_drain {
            self.dispatch(&outcome.account_id, Command::DrainOperations);
        }
        Ok(())
    }

    pub fn save_draft(&self, draft: Draft) -> Result<()> {
        self.save_draft_replacing(draft, None)
    }

    pub fn commit_outbox_edit_save_draft(&self, op_id: i64, draft: Draft) -> Result<()> {
        self.save_draft_replacing(draft, Some(op_id))
    }

    fn save_draft_replacing(&self, draft: Draft, replace_outbox_op_id: Option<i64>) -> Result<()> {
        if self
            .store
            .mailbox_by_role(&draft.account_id, MailboxRole::Drafts)?
            .is_none()
        {
            return Err(Error::InvalidInput("no drafts mailbox".into()));
        }
        let built = self.build(&draft, true)?;
        operations::enqueue_draft_replacing(
            &self.store,
            &draft.account_id,
            built.raw,
            built.message_id,
            draft.draft_email_id,
            replace_outbox_op_id,
        )?;
        if let Some(email_id) = draft.draft_email_id {
            self.drop_draft(&draft.account_id, email_id)?;
        }
        if replace_outbox_op_id.is_some() {
            self.notify_outbox_changed(draft.account_id.clone());
        }
        self.dispatch(&draft.account_id, Command::DrainOperations);
        Ok(())
    }

    pub fn delete_draft(&self, account_id: &str, email_id: i64) -> Result<()> {
        operations::cancel_waiting_drafts(&self.store, account_id, Some(email_id))?;
        self.drop_draft(account_id, email_id)?;
        self.dispatch(account_id, Command::DrainOperations);
        Ok(())
    }

    fn drop_draft(&self, account_id: &str, email_id: i64) -> Result<()> {
        let Some(drafts) = self
            .store
            .mailbox_by_role(account_id, MailboxRole::Drafts)?
        else {
            return Ok(());
        };
        let sources = self.store.move_emails(&[email_id], drafts.id, None)?;
        operations::enqueue_relocation(&self.store, account_id, sources, None, 0)?;
        self.events.mailboxes_changed(std::iter::once(drafts.id));
        Ok(())
    }

    fn build(&self, draft: &Draft, as_draft: bool) -> Result<Built> {
        let attachments = read_attachments(&draft.attachments)?;
        let account = self.store.account(&draft.account_id)?;
        let (in_reply_to, references) = match (draft.in_reply_to_email_id, draft.draft_email_id) {
            (Some(email_id), _) => {
                let context = self.store.reply_context(email_id)?;
                let mut references = context.references;
                references.extend(context.message_id.clone());
                (context.message_id, references)
            }
            (None, Some(email_id)) => {
                let references = self
                    .store
                    .reply_context(email_id)
                    .map(|context| context.references)
                    .unwrap_or_default();
                (references.last().cloned(), references)
            }
            (None, None) => (None, Vec::new()),
        };
        let from = draft.from.clone().unwrap_or_else(|| Address {
            name: Some(account.display_name.clone()),
            email: account.email.clone(),
        });
        let domain = from
            .email
            .rsplit_once('@')
            .map(|(_, domain)| domain)
            .unwrap_or("localhost");
        let message_id = format!("{}@{domain}", uuid::Uuid::new_v4());
        let built = mail_mime::build_message(OutgoingMessage {
            message_id: &message_id,
            from: &from,
            reply_to: draft.reply_to.as_ref(),
            to: &draft.to,
            cc: &draft.cc,
            bcc: &draft.bcc,
            subject: &draft.subject,
            body_text: &draft.body_text,
            body_html: draft.body_html.as_deref(),
            in_reply_to: in_reply_to.as_deref(),
            references: &references,
            attachments,
            calendar: draft.calendar.as_deref(),
            draft: as_draft,
        })?;
        Ok(Built {
            raw: String::from_utf8(built.raw)
                .map_err(|_| Error::InvalidInput("message is not 7-bit safe".into()))?,
            message_id,
            envelope_from: built.envelope_from,
            recipients: built.recipients,
        })
    }

    pub fn unsubscribe(&self, email_id: i64) -> Result<UnsubscribeOutcome> {
        let not_a_list = || Error::InvalidInput("not from a mailing list".into());
        let unsubscribe = self
            .store
            .body_unsubscribe(email_id)?
            .ok_or_else(not_a_list)?;
        if let (true, Some(url)) = (unsubscribe.one_click, unsubscribe.https_url.as_deref())
            && post_one_click(url).is_ok()
        {
            return Ok(UnsubscribeOutcome::Done);
        }
        if let Some(mailto) = unsubscribe.mailto.as_deref() {
            self.queue_send(self.unsubscribe_draft(email_id, mailto)?, false, None, None)?;
            return Ok(UnsubscribeOutcome::Done);
        }
        unsubscribe
            .https_url
            .map(|url| UnsubscribeOutcome::OpenInBrowser { url })
            .ok_or_else(not_a_list)
    }

    fn unsubscribe_draft(&self, email_id: i64, mailto: &str) -> Result<Draft> {
        let url = url::Url::parse(mailto)
            .map_err(|_| Error::InvalidInput(format!("invalid unsubscribe address: {mailto}")))?;
        let email = percent_encoding::percent_decode_str(url.path())
            .decode_utf8_lossy()
            .into_owned();
        let parameter = |name: &str| {
            url.query_pairs()
                .find(|(key, _)| key.eq_ignore_ascii_case(name))
                .map(|(_, value)| value.into_owned())
        };
        Ok(Draft {
            account_id: self.store.account_of_email(email_id)?,
            to: vec![Address { name: None, email }],
            cc: vec![],
            bcc: vec![],
            subject: parameter("subject").unwrap_or_else(|| "unsubscribe".into()),
            body_text: parameter("body").unwrap_or_else(|| "unsubscribe".into()),
            body_html: None,
            in_reply_to_email_id: None,
            draft_email_id: None,
            attachments: vec![],
            from: None,
            reply_to: None,
            calendar: None,
            follow_up_at: None,
        })
    }

    pub fn sync_now(&self, account_id: Option<&str>) {
        let account_ids: Vec<String> = match account_id {
            Some(account_id) => vec![account_id.to_owned()],
            None => self.accounts().keys().cloned().collect(),
        };
        for account_id in account_ids {
            self.dispatch(
                &account_id,
                Command::Sync {
                    mailbox_ids: None,
                    force: true,
                },
            );
        }
    }

    pub fn open_mailbox(&self, mailbox_id: i64) -> Result<()> {
        let mailbox = self.store.mailbox(mailbox_id)?;
        self.dispatch(
            &mailbox.account_id,
            Command::Sync {
                mailbox_ids: Some(vec![mailbox_id]),
                force: false,
            },
        );
        Ok(())
    }

    pub fn load_older(&self, mailbox_id: i64) -> Result<()> {
        let mailbox = self.store.mailbox(mailbox_id)?;
        self.dispatch(&mailbox.account_id, Command::LoadOlder { mailbox_id });
        Ok(())
    }

    pub fn on_foreground(self: &Arc<Self>) {
        let _ = self.surface_due_reminders();
        self.restart_stalled_workers(self.backgrounded_at.load(Ordering::SeqCst));
        if self.foreground.swap(true, Ordering::SeqCst) {
            return;
        }
        let account_ids: Vec<String> = self.accounts().keys().cloned().collect();
        for account_id in &account_ids {
            self.start_idle(account_id);
            self.dispatch(
                account_id,
                Command::Sync {
                    mailbox_ids: None,
                    force: false,
                },
            );
        }
        let engine = Arc::downgrade(self);
        let ticker = self.runtime.spawn(async move {
            loop {
                let interval = match engine.upgrade() {
                    Some(engine) => {
                        let accounts = engine.accounts();
                        let all_idle = !accounts.is_empty()
                            && accounts.values().all(|handle| {
                                !handle.idle_unsupported.load(Ordering::SeqCst)
                                    && handle.idle.as_ref().is_some_and(|idle| !idle.is_finished())
                            });
                        if all_idle {
                            PERIODIC_SYNC_INTERVAL
                        } else {
                            PERIODIC_SYNC_INTERVAL_FALLBACK
                        }
                    }
                    None => return,
                };
                tokio::time::sleep(interval).await;
                let Some(engine) = engine.upgrade() else {
                    return;
                };
                engine.restart_stalled_workers(now_millis() - STALLED_WORKER_TIMEOUT_MS);
                let account_ids: Vec<String> = engine.accounts().keys().cloned().collect();
                for account_id in account_ids {
                    engine.dispatch(
                        &account_id,
                        Command::Sync {
                            mailbox_ids: None,
                            force: false,
                        },
                    );
                }
            }
        });
        if let Some(previous) = self
            .ticker
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
            .replace(ticker)
        {
            previous.abort();
        }
    }

    pub async fn check_new_mail(&self, budget: Duration) -> Result<Vec<NewMessage>> {
        self.check_new_mail_inner(None, budget).await
    }

    pub async fn check_new_mail_for_account(
        &self,
        account_id: &str,
        budget: Duration,
    ) -> Result<Vec<NewMessage>> {
        self.check_new_mail_inner(Some(account_id), budget).await
    }

    async fn check_new_mail_inner(
        &self,
        target_account_id: Option<&str>,
        budget: Duration,
    ) -> Result<Vec<NewMessage>> {
        let watching_in_background =
            self.background_watch.load(Ordering::SeqCst) && !self.foreground.load(Ordering::SeqCst);
        if watching_in_background {
            self.restart_stalled_workers(now_millis() - STALLED_WORKER_TIMEOUT_MS);
        }
        let replies: Vec<oneshot::Receiver<()>> = self
            .accounts()
            .iter()
            .filter(|(id, _)| target_account_id.is_none_or(|target| id.as_str() == target))
            .filter_map(|(_, handle)| {
                let (reply, receiver) = oneshot::channel();
                handle
                    .commands
                    .send(Command::SyncInboxes { reply })
                    .ok()
                    .map(|_| receiver)
            })
            .collect();
        if target_account_id.is_some() && replies.is_empty() {
            return Ok(Vec::new());
        }
        let _ = tokio::time::timeout(budget, async {
            for reply in replies {
                let _ = reply.await;
            }
        })
        .await;
        if watching_in_background {
            self.refresh_idle();
        }
        let store = self.store.clone();
        let target_owned = target_account_id.map(str::to_owned);
        let mut found = run_blocking(move || {
            let mut found = Vec::new();
            match target_owned {
                Some(account_id) => {
                    found.extend(store.take_new_mail(&account_id)?);
                }
                None => {
                    for account in store.list_accounts()? {
                        found.extend(store.take_new_mail(&account.id)?);
                    }
                }
            }
            Ok(found)
        })
        .await?;
        found.sort_by_key(|message| message.email.received_at);
        if !self.foreground.load(Ordering::SeqCst) {
            for (id, handle) in self.accounts().iter() {
                if target_account_id.is_none_or(|target| id.as_str() == target) {
                    let _ = handle.commands.send(Command::Disconnect);
                }
            }
        }
        Ok(found)
    }

    pub fn on_background(&self) {
        for account in self.store.list_accounts().unwrap_or_default() {
            let _ = self.store.advance_notified_until(&account.id);
        }
        self.backgrounded_at.store(now_millis(), Ordering::SeqCst);
        if !self.foreground.swap(false, Ordering::SeqCst) {
            return;
        }
        if let Some(ticker) = self
            .ticker
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
            .take()
        {
            ticker.abort();
        }
        let keep_watching = self.background_watch.load(Ordering::SeqCst);
        for handle in self.accounts().values_mut() {
            if !keep_watching && let Some(idle) = handle.idle.take() {
                idle.abort();
            }
            let _ = handle.commands.send(Command::Disconnect);
        }
    }

    pub fn set_background_watch(&self, enabled: bool) {
        self.background_watch.store(enabled, Ordering::SeqCst);
        if enabled {
            let account_ids: Vec<String> = self.accounts().keys().cloned().collect();
            for account_id in &account_ids {
                self.start_idle(account_id);
            }
        } else if !self.foreground.load(Ordering::SeqCst) {
            for handle in self.accounts().values_mut() {
                if let Some(idle) = handle.idle.take() {
                    idle.abort();
                }
            }
        }
    }

    pub fn unread_inbox_email_ids(&self, email_ids: &[i64]) -> Result<Vec<i64>> {
        self.store.unread_inbox_email_ids(email_ids)
    }

    pub fn take_new_mail(&self, account_id: &str) -> Result<Vec<NewMessage>> {
        self.store.take_new_mail(account_id)
    }

    pub fn pending_notifications(&self, account_id: Option<&str>) -> Result<Vec<NewMessage>> {
        self.store.pending_notifications(account_id)
    }

    pub fn acknowledge_notifications(&self, email_ids: &[i64]) -> Result<()> {
        self.store.acknowledge_notifications(email_ids)
    }

    pub fn stream_notification_states(
        &self,
        keys: &[StreamStateKey],
    ) -> Result<Vec<StreamNotificationState>> {
        self.store.stream_notification_states(keys)
    }

    pub fn persist_notification_routing_batch(
        &self,
        stream_states: &[StreamNotificationState],
        digest_items: &[DigestEnqueueItem],
    ) -> Result<()> {
        self.store
            .persist_notification_routing_batch(stream_states, digest_items)
    }

    pub fn resolve_stale_stream_summary_ids(&self, handled_email_ids: &[i64]) -> Result<Vec<i32>> {
        self.store
            .resolve_stale_stream_summary_ids(handled_email_ids)
    }

    pub fn drain_due_digest_items(&self, now_ms: i64) -> Result<Vec<DigestItem>> {
        self.store.drain_due_digest_items(now_ms)
    }

    fn watching(&self) -> bool {
        self.foreground.load(Ordering::SeqCst) || self.background_watch.load(Ordering::SeqCst)
    }

    fn refresh_idle(&self) {
        let account_ids: Vec<String> = self
            .accounts()
            .values()
            .map(|handle| {
                if handle.idle.as_ref().is_some_and(|idle| !idle.is_finished()) {
                    handle.idle_refresh.notify_one();
                }
                handle.account.id.clone()
            })
            .collect();
        for account_id in &account_ids {
            self.start_idle(account_id);
        }
    }

    fn start_idle(&self, account_id: &str) {
        let mut accounts = self.accounts();
        let Some(handle) = accounts.get_mut(account_id) else {
            return;
        };
        if handle.idle_unsupported.load(Ordering::SeqCst) {
            return;
        }
        if handle.idle.as_ref().is_some_and(|idle| !idle.is_finished()) {
            return;
        }
        let watch = InboxWatch {
            account: handle.account.clone(),
            secret: handle.secret.clone(),
            tokens: handle.tokens.clone(),
            events: self.events.clone(),
            store: self.store.clone(),
            commands: handle.commands.clone(),
            foreground: self.foreground.clone(),
            background_watch: self.background_watch.clone(),
            refresh: handle.idle_refresh.clone(),
            idle_unsupported: handle.idle_unsupported.clone(),
            secret_version: handle.secret_version.clone(),
        };
        handle.idle = Some(self.runtime.spawn(watch.run()));
    }
}

fn announce_new_mail(
    store: &Store,
    events: &Events,
    foreground: &AtomicBool,
    background_watch: &AtomicBool,
    account_id: &str,
) {
    if !foreground.load(Ordering::SeqCst)
        && background_watch.load(Ordering::SeqCst)
        && store.has_new_mail(account_id).unwrap_or(false)
    {
        events.emit(CoreEvent::NewMail {
            account_id: account_id.to_string(),
        });
    }
}

fn spawn_imap_logout(connection: proto_imap::ImapConnection) {
    tokio::spawn(async move {
        connection.logout().await;
    });
}

async fn verify_imap_and_smtp<T, ImapFut, SmtpFut, LogoutFn>(
    imap: ImapFut,
    smtp: SmtpFut,
    on_imap_connected: LogoutFn,
) -> Result<()>
where
    ImapFut: std::future::Future<Output = Result<T>>,
    SmtpFut: std::future::Future<Output = Result<()>>,
    LogoutFn: FnOnce(T),
{
    tokio::pin!(imap);
    tokio::pin!(smtp);

    tokio::select! {
        biased;
        imap_result = &mut imap => {
            match imap_result {
                Ok(connection) => {
                    on_imap_connected(connection);
                    smtp.await
                }
                Err(error) => Err(error),
            }
        }
        smtp_result = &mut smtp => {
            match imap.await {
                Ok(connection) => {
                    on_imap_connected(connection);
                    smtp_result
                }
                Err(error) => Err(error),
            }
        }
    }
}

async fn verify_oauth_imap_and_smtp<T, ImapFut, SmtpFut, LogoutFn>(
    imap: ImapFut,
    smtp: SmtpFut,
    imap_host: &str,
    smtp_host: &str,
    email: &str,
    on_imap_connected: LogoutFn,
) -> Result<()>
where
    ImapFut: std::future::Future<Output = Result<T>>,
    SmtpFut: std::future::Future<Output = Result<()>>,
    LogoutFn: FnOnce(T),
{
    verify_imap_and_smtp(
        async {
            imap.await
                .map_err(|error| refused_sign_in(error, imap_host, email))
        },
        async {
            match smtp.await {
                Ok(()) | Err(Error::Server(_)) => Ok(()),
                Err(error) => Err(refused_sign_in(error, smtp_host, email)),
            }
        },
        on_imap_connected,
    )
    .await
}

fn refused_sign_in(error: Error, host: &str, email: &str) -> Error {
    match error {
        Error::Auth => Error::Server(format!("{host} refused the sign-in of {email}")),
        other => other,
    }
}

struct InboxWatch {
    account: Account,
    secret: Secret,
    tokens: TokenCache,
    events: Events,
    store: Arc<Store>,
    commands: mpsc::UnboundedSender<Command>,
    foreground: Arc<AtomicBool>,
    background_watch: Arc<AtomicBool>,
    refresh: Arc<Notify>,
    idle_unsupported: Arc<AtomicBool>,
    secret_version: Arc<AtomicU64>,
}

fn idle_reconnect_delay(attempt: u32, account_id: &str) -> Duration {
    let base_secs = IDLE_BACKOFF_SECS
        .get(attempt as usize)
        .copied()
        .unwrap_or(*IDLE_BACKOFF_SECS.last().unwrap());
    let base_ms = base_secs * 1000;
    let seed = (now_millis() as u64)
        .wrapping_mul(6364136223846793005)
        .wrapping_add(
            account_id
                .bytes()
                .fold(0u64, |acc, b| acc.wrapping_mul(31).wrapping_add(b as u64)),
        );
    let jitter_ms = seed % (base_ms / 4).max(1);
    Duration::from_millis(base_ms + jitter_ms)
}

impl InboxWatch {
    fn has_secret(&self) -> bool {
        self.secret
            .read()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
            .is_some()
    }

    async fn run(self) {
        let mut attempt = 0u32;
        let mut auth_failed_version: Option<u64> = None;
        loop {
            let current_version = self.secret_version.load(Ordering::SeqCst);
            if !self.has_secret() || auth_failed_version == Some(current_version) {
                self.refresh.notified().await;
                continue;
            }
            let store = self.store.clone();
            let account_id = self.account.id.clone();
            let inbox =
                run_blocking(move || store.mailbox_by_role(&account_id, MailboxRole::Inbox))
                    .await
                    .ok()
                    .flatten();
            if let Some(inbox) = inbox {
                let credential = match credentials::credential(
                    &self.account,
                    &self.secret,
                    &self.tokens,
                    &self.events,
                )
                .await
                {
                    Ok(credential) => credential,
                    Err(Error::Auth) => {
                        auth_failed_version = Some(current_version);
                        self.refresh.notified().await;
                        continue;
                    }
                    Err(_) => {
                        let delay = idle_reconnect_delay(attempt, &self.account.id);
                        attempt = attempt.saturating_add(1);
                        tokio::select! {
                            () = tokio::time::sleep(delay) => {}
                            () = self.refresh.notified() => {
                                attempt = 0;
                            }
                        }
                        continue;
                    }
                };
                match proto_imap::connect(&self.account.imap, &self.account.username, &credential)
                    .await
                {
                    Ok(mut connection) => {
                        if !connection.capabilities.idle {
                            self.idle_unsupported.store(true, Ordering::SeqCst);
                            connection.logout().await;
                            return;
                        }
                        if !self.foreground.load(Ordering::SeqCst) {
                            self.catch_up().await;
                        }
                        loop {
                            match connection
                                .wait_for_changes(
                                    &inbox.remote_name,
                                    IDLE_RENEWAL,
                                    self.refresh.notified(),
                                )
                                .await
                            {
                                Ok((next, changed)) => {
                                    attempt = 0;
                                    connection = next;
                                    if changed {
                                        self.catch_up().await;
                                    }
                                }
                                Err(Error::Auth) => {
                                    auth_failed_version = Some(current_version);
                                    break;
                                }
                                Err(_) => break,
                            }
                        }
                        if auth_failed_version == Some(current_version) {
                            self.refresh.notified().await;
                            continue;
                        }
                    }
                    Err(Error::Auth) => {
                        auth_failed_version = Some(current_version);
                        self.refresh.notified().await;
                        continue;
                    }
                    Err(_) => {}
                }
            }
            let delay = idle_reconnect_delay(attempt, &self.account.id);
            attempt = attempt.saturating_add(1);
            tokio::select! {
                () = tokio::time::sleep(delay) => {}
                () = self.refresh.notified() => {
                    attempt = 0;
                }
            }
        }
    }

    async fn catch_up(&self) {
        let (reply, synced) = oneshot::channel();
        if self.commands.send(Command::SyncInboxes { reply }).is_ok() && synced.await.is_ok() {
            let store = self.store.clone();
            let events = self.events.clone();
            let foreground = self.foreground.clone();
            let background_watch = self.background_watch.clone();
            let account_id = self.account.id.clone();
            let _ = run_blocking(move || {
                announce_new_mail(&store, &events, &foreground, &background_watch, &account_id);
                Ok(())
            })
            .await;
        }
    }
}

fn post_one_click(url: &str) -> Result<()> {
    let response = mail_auth::http_agent(url, UNSUBSCRIBE_TIMEOUT)
        .post(url)
        .send_form([("List-Unsubscribe", "One-Click")])
        .map_err(|error| Error::Network(error.to_string()))?;
    if response.status().is_success() {
        Ok(())
    } else {
        Err(Error::Network(format!(
            "HTTP {}",
            response.status().as_u16()
        )))
    }
}

fn read_attachments(attachments: &[OutgoingAttachment]) -> Result<Vec<AttachmentContent>> {
    let unreadable = |attachment: &OutgoingAttachment| {
        Error::InvalidInput(format!("cannot read attachment {}", attachment.filename))
    };
    let mut total = 0;
    for attachment in attachments {
        total += std::fs::metadata(&attachment.path)
            .map_err(|_| unreadable(attachment))?
            .len();
    }
    if total > MAX_ATTACHMENTS_BYTES {
        return Err(Error::InvalidInput(format!(
            "attachments exceed {MAX_ATTACHMENTS_BYTES} bytes"
        )));
    }
    attachments
        .iter()
        .map(|attachment| {
            Ok(AttachmentContent {
                filename: attachment.filename.clone(),
                mime_type: attachment.mime_type.clone(),
                bytes: std::fs::read(&attachment.path).map_err(|_| unreadable(attachment))?,
                content_id: attachment.content_id.clone(),
                is_inline: attachment.is_inline,
            })
        })
        .collect()
}

pub(crate) fn safe_file_name(filename: &str) -> String {
    let basename = filename
        .rsplit(['/', '\\'])
        .find(|segment| !segment.is_empty())
        .unwrap_or("");
    let cleaned: String = basename
        .chars()
        .map(|character| {
            if matches!(character, '/' | '\\' | '\0') || character.is_control() {
                '_'
            } else {
                character
            }
        })
        .take(200)
        .collect();
    let trimmed = cleaned.trim().trim_start_matches('.');
    if trimmed.is_empty() || trimmed == "." || trimmed == ".." {
        "file".to_owned()
    } else {
        trimmed.to_owned()
    }
}

pub(crate) fn find_cached_contained_file(directory: &Path, subdir: &str) -> Option<String> {
    if directory.as_os_str().is_empty() {
        return None;
    }
    let canonical_dir = std::fs::canonicalize(directory).ok()?;
    let safe_subdir = safe_file_name(subdir);
    let parent = canonical_dir.join(&safe_subdir);
    let canonical_parent = std::fs::canonicalize(&parent).ok()?;
    if !canonical_parent.starts_with(&canonical_dir) {
        return None;
    }
    let entries = std::fs::read_dir(&canonical_parent).ok()?;
    for entry in entries.flatten() {
        let path = entry.path();
        if let Ok(meta) = std::fs::symlink_metadata(&path)
            && meta.file_type().is_file()
            && meta.len() > 0
        {
            return Some(path.to_string_lossy().into_owned());
        }
    }
    None
}

pub(crate) fn write_contained_file(
    directory: &Path,
    subdir: &str,
    filename: &str,
    bytes: &[u8],
) -> Result<String> {
    if directory.as_os_str().is_empty() {
        return Err(Error::InvalidInput("empty directory".into()));
    }
    std::fs::create_dir_all(directory).map_err(|error| Error::Storage(error.to_string()))?;
    let canonical_dir =
        std::fs::canonicalize(directory).map_err(|error| Error::Storage(error.to_string()))?;
    let safe_subdir = safe_file_name(subdir);
    let safe_name = safe_file_name(filename);
    let parent = canonical_dir.join(&safe_subdir);
    std::fs::create_dir_all(&parent).map_err(|error| Error::Storage(error.to_string()))?;
    let canonical_parent =
        std::fs::canonicalize(&parent).map_err(|error| Error::Storage(error.to_string()))?;
    if !canonical_parent.starts_with(&canonical_dir) {
        return Err(Error::InvalidInput("target path escapes directory".into()));
    }
    let target = canonical_parent.join(&safe_name);
    if target.parent() != Some(canonical_parent.as_path()) {
        return Err(Error::InvalidInput(
            "target filename escapes directory".into(),
        ));
    }
    if std::fs::symlink_metadata(&target)
        .map(|meta| meta.file_type().is_symlink())
        .unwrap_or(false)
    {
        return Err(Error::InvalidInput("refusing to overwrite symlink".into()));
    }
    std::fs::write(&target, bytes).map_err(|error| Error::Storage(error.to_string()))?;
    Ok(target.to_string_lossy().into_owned())
}

pub fn save_attachment_from_file(path: &Path, index: u32, directory: &Path) -> Result<String> {
    let raw = std::fs::read(path).map_err(|error| Error::Storage(error.to_string()))?;
    let (filename, bytes) = mail_mime::attachment(&raw, index).ok_or(Error::NotFound)?;
    let stem = path
        .file_stem()
        .map(|stem| stem.to_string_lossy().into_owned())
        .unwrap_or_default();
    let subdir = format!("{}-{index}", safe_file_name(&stem));
    write_contained_file(directory, &subdir, &filename, &bytes)
}

pub fn save_attachments_from_file(
    path: &Path,
    indices: &[u32],
    directory: &Path,
) -> Result<Vec<Result<String>>> {
    if indices.is_empty() {
        return Ok(Vec::new());
    }
    let raw = std::fs::read(path).map_err(|error| Error::Storage(error.to_string()))?;
    let mut seen = HashSet::with_capacity(indices.len());
    let mut unique_indices = Vec::with_capacity(indices.len());
    for &index in indices {
        if seen.insert(index) {
            unique_indices.push(index);
        }
    }
    let extracted = mail_mime::attachments(&raw, &unique_indices);
    let stem = path
        .file_stem()
        .map(|stem| stem.to_string_lossy().into_owned())
        .unwrap_or_default();
    let safe_stem = safe_file_name(&stem);
    let mut outcomes = HashMap::with_capacity(unique_indices.len());
    for (index, item) in unique_indices.into_iter().zip(extracted) {
        let outcome = match item {
            Some((filename, bytes)) => {
                let subdir = format!("{safe_stem}-{index}");
                write_contained_file(directory, &subdir, &filename, &bytes)
            }
            None => Err(Error::NotFound),
        };
        outcomes.insert(index, outcome);
    }
    Ok(indices
        .iter()
        .map(|index| outcomes.get(index).cloned().unwrap_or(Err(Error::NotFound)))
        .collect())
}

pub fn read_message_file(path: &Path) -> Result<mail_model::SavedMessage> {
    let raw = std::fs::read(path).map_err(|error| Error::Storage(error.to_string()))?;
    mail_mime::read_message(&raw)
}

pub fn readable_image(path: &Path) -> Result<Option<String>> {
    let bytes = std::fs::read(path).map_err(|error| Error::Storage(error.to_string()))?;
    let Some(png) = mail_mime::readable_png(&bytes) else {
        return Ok(None);
    };
    let target = path.with_extension("png");
    std::fs::write(&target, png).map_err(|error| Error::Storage(error.to_string()))?;
    Ok(Some(target.to_string_lossy().into_owned()))
}

fn legacy_subject_from_raw(store: &Store, op_id: i64, inline_raw: &str) -> Option<String> {
    if !inline_raw.is_empty() {
        return mail_mime::parse_summary(inline_raw.as_bytes(), &[]).subject;
    }
    let blob = store.operation_blob(op_id).ok().flatten()?;
    mail_mime::parse_summary(&blob, &[]).subject
}

fn parse_outbox_message(store: &Store, op: OutboxOperation) -> OutboxMessage {
    let (recipients, subject, send_state, scheduled_at) =
        match serde_json::from_str::<Operation>(&op.payload) {
            Ok(Operation::Send {
                raw,
                recipients,
                subject,
                state,
                scheduled_at,
                ..
            }) => {
                let subject = match subject {
                    Some(subject) => subject,
                    None => legacy_subject_from_raw(store, op.id, &raw).unwrap_or_default(),
                };
                (recipients, subject, state, scheduled_at)
            }
            _ => (
                Vec::new(),
                String::new(),
                operations::SendState::Queued,
                None,
            ),
        };
    let status = if op.failed {
        OutboxStatus::Failed
    } else if op.in_flight || send_state == operations::SendState::Sending {
        OutboxStatus::Sending
    } else if let Some(ts) = scheduled_at
        && ts > now_millis()
    {
        OutboxStatus::Scheduled
    } else {
        OutboxStatus::Queued
    };
    OutboxMessage {
        id: op.id,
        account_id: op.account_id,
        recipients,
        subject,
        created_at: op.created_at,
        scheduled_at,
        status,
        attempts: op.attempts,
        last_error: op.last_error,
        in_flight: op.in_flight,
    }
}

fn reconstruct_draft_from_outbox(
    op: &OutboxOperation,
    raw_blob: Option<Vec<u8>>,
    attachment_directory: &Path,
) -> Result<Draft> {
    let Operation::Send {
        raw,
        recipients,
        follow_up_at,
        ..
    } = serde_json::from_str::<Operation>(&op.payload)
        .map_err(|_| Error::InvalidInput("unreadable outbox operation".into()))?
    else {
        return Err(Error::InvalidInput("operation is not a send".into()));
    };

    let raw_bytes = match raw_blob {
        Some(blob) => blob,
        None if !raw.is_empty() => raw.into_bytes(),
        None => return Err(Error::InvalidInput("missing outbox raw payload".into())),
    };
    let parsed = mail_mime::read_message_with_attachments(&raw_bytes)?;
    let saved = parsed.message;

    let mut known_visible: std::collections::HashSet<String> = saved
        .to
        .iter()
        .chain(&saved.cc)
        .chain(&saved.body.bcc)
        .map(|addr| addr.email.trim().to_ascii_lowercase())
        .collect();
    let mut bcc = saved.body.bcc;
    for recipient in recipients {
        let normalized = recipient.trim().to_ascii_lowercase();
        if !normalized.is_empty() && known_visible.insert(normalized) {
            bcc.push(Address {
                name: None,
                email: recipient,
            });
        }
    }

    let mut attachments = Vec::with_capacity(parsed.attachments.len());
    for attachment in parsed.attachments {
        let path = write_contained_file(
            attachment_directory,
            &format!("outbox-{}-{}", op.id, attachment.index),
            &attachment.filename,
            &attachment.bytes,
        )?;
        attachments.push(OutgoingAttachment {
            path,
            filename: attachment.filename,
            mime_type: attachment.mime_type,
            content_id: None,
            is_inline: false,
        });
    }

    Ok(Draft {
        account_id: op.account_id.clone(),
        to: saved.to,
        cc: saved.cc,
        bcc,
        subject: saved.subject,
        body_text: saved.body.text,
        body_html: saved.body.html,
        in_reply_to_email_id: None,
        draft_email_id: None,
        attachments,
        from: saved.from.into_iter().next(),
        reply_to: mail_mime::parse_summary(&raw_bytes, &[])
            .reply_to
            .into_iter()
            .next(),
        calendar: saved.body.calendar,
        follow_up_at,
    })
}

struct PreparedOutboxFailure {
    op_id: i64,
    account_id: String,
    subject: Option<String>,
    recipients: Vec<String>,
    error_message: String,
}

fn prepare_outbox_failed_op(store: &Store, op: &OutboxOperation) -> PreparedOutboxFailure {
    let (subject, recipients) = match serde_json::from_str::<Operation>(&op.payload) {
        Ok(Operation::Send {
            raw,
            recipients,
            subject,
            ..
        }) => {
            let subject = match subject {
                Some(subject) => Some(subject),
                None => legacy_subject_from_raw(store, op.id, &raw),
            };
            (subject, recipients)
        }
        _ => (None, Vec::new()),
    };
    PreparedOutboxFailure {
        op_id: op.id,
        account_id: op.account_id.clone(),
        subject,
        recipients,
        error_message: op
            .last_error
            .clone()
            .unwrap_or_else(|| "send interrupted while in progress".into()),
    }
}

fn prepare_reset_in_flight_failed_sends(
    store: &Store,
    account_id: Option<&str>,
) -> Result<(Vec<PreparedOutboxFailure>, u32)> {
    let failed_sends = store.reset_in_flight_operations(account_id)?;
    if failed_sends.is_empty() {
        return Ok((Vec::new(), 0));
    }
    let prepared = failed_sends
        .iter()
        .map(|op| prepare_outbox_failed_op(store, op))
        .collect();
    let failed_count = store.failed_send_count(None).unwrap_or(1);
    Ok((prepared, failed_count))
}

pub(crate) fn emit_outbox_changed(events: &Events, account_id: Option<String>, failed_count: u32) {
    events.emit(CoreEvent::OutboxChanged {
        account_id,
        failed_count,
        failed_op_id: None,
        failed_subject: None,
        failed_recipient: None,
        error_message: None,
    });
}

pub(crate) fn emit_outbox_failed_raw(
    events: &Events,
    op_id: i64,
    account_id: String,
    subject: Option<String>,
    recipients: &[String],
    error_message: String,
    failed_count: u32,
) {
    let subject = subject.filter(|value| !value.is_empty());
    let recipient = recipients.first().cloned();
    events.emit(CoreEvent::OutboxChanged {
        account_id: Some(account_id),
        failed_count,
        failed_op_id: Some(op_id),
        failed_subject: subject,
        failed_recipient: recipient,
        error_message: Some(error_message),
    });
}

pub(crate) fn emit_outbox_failed_op(store: &Store, events: &Events, op: &OutboxOperation) {
    let failure = prepare_outbox_failed_op(store, op);
    let failed_count = store.failed_send_count(None).unwrap_or(1);
    emit_outbox_failed_raw(
        events,
        failure.op_id,
        failure.account_id,
        failure.subject,
        &failure.recipients,
        failure.error_message,
        failed_count,
    );
}

fn sanitize_diagnostic_detail(message: &str, secrets: &[&str]) -> Option<String> {
    let mut sanitized = message.trim().to_owned();
    for secret in secrets {
        if !secret.is_empty() {
            sanitized = sanitized.replace(secret, "[REDACTED]");
        }
    }
    let single_line: String = sanitized
        .chars()
        .map(|ch| if ch.is_control() { ' ' } else { ch })
        .collect();
    let trimmed = single_line.split_whitespace().collect::<Vec<_>>().join(" ");
    if trimmed.is_empty() {
        return None;
    }
    let truncated: String = trimmed.chars().take(160).collect();
    Some(truncated)
}

fn classify_stage_error(error: &Error, secrets: &[&str]) -> mail_model::ConnectionStageOutcome {
    use mail_model::{ConnectionStageErrorKind, ConnectionStageOutcome, ConnectionStageStatus};

    let (error_kind, detail) = match error {
        Error::Auth => (ConnectionStageErrorKind::Auth, None),
        Error::InvalidInput(message) => (
            ConnectionStageErrorKind::InvalidInput,
            sanitize_diagnostic_detail(message, secrets),
        ),
        Error::Server(message) => {
            let lower = message.to_ascii_lowercase();
            let kind = if lower.contains("starttls") || lower.contains("tls") {
                ConnectionStageErrorKind::Tls
            } else {
                ConnectionStageErrorKind::Server
            };
            (kind, sanitize_diagnostic_detail(message, secrets))
        }
        Error::Network(message) => {
            let lower = message.to_ascii_lowercase();
            let kind = if lower.contains("timed out") || lower.contains("timeout") {
                ConnectionStageErrorKind::Timeout
            } else if lower.contains("tls")
                || lower.contains("ssl")
                || lower.contains("starttls")
                || lower.contains("certificate")
                || lower.contains("handshake")
                || lower.contains("invalid dnsname")
                || lower.contains("unexpected eof")
            {
                ConnectionStageErrorKind::Tls
            } else if lower.contains("connection refused")
                || lower.contains("unreachable")
                || lower.contains("failed to lookup")
                || lower.contains("dns")
                || lower.contains("no route")
                || lower.contains("connection reset")
            {
                ConnectionStageErrorKind::Unreachable
            } else {
                ConnectionStageErrorKind::Network
            };
            (kind, sanitize_diagnostic_detail(message, secrets))
        }
        other => (
            ConnectionStageErrorKind::Network,
            sanitize_diagnostic_detail(&other.to_string(), secrets),
        ),
    };

    ConnectionStageOutcome {
        status: ConnectionStageStatus::Failed,
        error_kind: Some(error_kind),
        detail,
    }
}

#[cfg(test)]
#[path = "../../../tests/mail_sync/test_support.rs"]
pub(crate) mod test_support;

#[cfg(test)]
#[path = "../../../tests/mail_sync/lib.rs"]
mod tests;

#[cfg(test)]
mod security_tests {
    use super::*;

    #[test]
    fn classify_stage_error_redacts_secrets_and_maps_kinds() {
        let auth = classify_stage_error(&Error::Auth, &["s3cr3t"]);
        assert_eq!(auth.status, mail_model::ConnectionStageStatus::Failed);
        assert_eq!(
            auth.error_kind,
            Some(mail_model::ConnectionStageErrorKind::Auth)
        );
        assert_eq!(auth.detail, None);

        let refused = classify_stage_error(
            &Error::Network("Connection refused for s3cr3t".into()),
            &["s3cr3t"],
        );
        assert_eq!(
            refused.error_kind,
            Some(mail_model::ConnectionStageErrorKind::Unreachable)
        );
        assert!(refused.detail.as_deref().unwrap().contains("[REDACTED]"));
        assert!(!refused.detail.as_deref().unwrap().contains("s3cr3t"));

        let tls = classify_stage_error(
            &Error::Network("TLS handshake failed: invalid certificate".into()),
            &[],
        );
        assert_eq!(
            tls.error_kind,
            Some(mail_model::ConnectionStageErrorKind::Tls)
        );

        let timeout =
            classify_stage_error(&Error::Network("SMTP connection timed out".into()), &[]);
        assert_eq!(
            timeout.error_kind,
            Some(mail_model::ConnectionStageErrorKind::Timeout)
        );
    }

    #[test]
    fn safe_file_name_sanitizes_traversal_and_control_chars() {
        assert_eq!(safe_file_name("../../etc/passwd"), "passwd");
        assert_eq!(safe_file_name("..\\..\\secret.txt"), "secret.txt");
        assert_eq!(safe_file_name(".."), "file");
        assert_eq!(safe_file_name("."), "file");
        assert_eq!(safe_file_name(""), "file");
        assert_eq!(safe_file_name("...hidden"), "hidden");
        assert_eq!(safe_file_name("a/b/foo\r\nbar.txt"), "foo__bar.txt");
    }

    #[test]
    fn write_contained_file_keeps_output_inside_canonical_directory() {
        let base = std::env::temp_dir().join(format!(
            "mail-sync-contained-{}-{}",
            std::process::id(),
            mail_model::now_millis()
        ));
        std::fs::create_dir_all(&base).unwrap();
        let written = write_contained_file(&base, "42-0", "../../evil.txt", b"hello").unwrap();
        let canonical_base = std::fs::canonicalize(&base).unwrap();
        let written_path = std::fs::canonicalize(&written).unwrap();
        assert!(written_path.starts_with(&canonical_base));
        assert_eq!(written_path.file_name().unwrap(), "evil.txt");
        assert_eq!(std::fs::read(&written_path).unwrap(), b"hello");

        #[cfg(unix)]
        {
            let outside = base.join("outside.txt");
            std::fs::write(&outside, b"original").unwrap();
            let sub = canonical_base.join("43-0");
            std::fs::create_dir_all(&sub).unwrap();
            let link = sub.join("link.txt");
            std::os::unix::fs::symlink(&outside, &link).unwrap();
            let err = write_contained_file(&base, "43-0", "link.txt", b"pwned").unwrap_err();
            assert!(matches!(err, Error::InvalidInput(_)), "{err:?}");
            assert_eq!(std::fs::read(&outside).unwrap(), b"original");
        }

        std::fs::remove_dir_all(&base).ok();
    }
}
