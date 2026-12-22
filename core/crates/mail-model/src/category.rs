pub const CLASSIFIER_VERSION: i64 = 6;

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Default, Hash)]
pub enum Category {
    #[default]
    Primary,
    Transactions,
    Updates,
    Promotions,
}

impl Category {
    pub fn code(self) -> i64 {
        self as i64
    }

    pub fn from_code(code: i64) -> Category {
        match code {
            1 => Category::Transactions,
            2 => Category::Updates,
            3 => Category::Promotions,
            _ => Category::Primary,
        }
    }
}

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct SendingSignals {
    pub bulk: bool,
    pub automated: bool,
    pub marketing: bool,
    pub one_click: bool,
}

impl SendingSignals {
    pub fn bits(self) -> i64 {
        i64::from(self.bulk)
            | i64::from(self.automated) << 1
            | i64::from(self.marketing) << 2
            | i64::from(self.one_click) << 3
    }

    pub fn from_bits(bits: i64) -> SendingSignals {
        SendingSignals {
            bulk: bits & 1 != 0,
            automated: bits & 1 << 1 != 0,
            marketing: bits & 1 << 2 != 0,
            one_click: bits & 1 << 3 != 0,
        }
    }
}

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct BypassSignals {
    pub otp_code: bool,
    pub security_alert: bool,
    pub has_calendar: bool,
    pub human_correspondent: bool,
    pub user_replied_or_starred: bool,
}

impl BypassSignals {
    pub const OTP_CODE_BIT: i64 = 1 << 0;
    pub const SECURITY_ALERT_BIT: i64 = 1 << 1;
    pub const HAS_CALENDAR_BIT: i64 = 1 << 2;
    pub const HUMAN_CORRESPONDENT_BIT: i64 = 1 << 3;
    pub const USER_REPLIED_OR_STARRED_BIT: i64 = 1 << 4;

    pub fn bits(self) -> i64 {
        i64::from(self.otp_code)
            | i64::from(self.security_alert) << 1
            | i64::from(self.has_calendar) << 2
            | i64::from(self.human_correspondent) << 3
            | i64::from(self.user_replied_or_starred) << 4
    }

    pub fn from_bits(bits: i64) -> BypassSignals {
        BypassSignals {
            otp_code: bits & Self::OTP_CODE_BIT != 0,
            security_alert: bits & Self::SECURITY_ALERT_BIT != 0,
            has_calendar: bits & Self::HAS_CALENDAR_BIT != 0,
            human_correspondent: bits & Self::HUMAN_CORRESPONDENT_BIT != 0,
            user_replied_or_starred: bits & Self::USER_REPLIED_OR_STARRED_BIT != 0,
        }
    }

    pub fn any(self) -> bool {
        self.bits() != 0
    }
}

const NO_REPLY: &[&str] = &[
    "noreply",
    "donotreply",
    "dontreply",
    "nepasrepondre",
    "noreponse",
    "norespond",
    "nonrispondere",
    "noresponder",
    "nichtantworten",
    "naoresponda",
    "nietantwoorden",
];

const PROGRAM_SENDERS: &[&str] = &[
    "notification",
    "notifications",
    "notify",
    "notifier",
    "notice",
    "notices",
    "alert",
    "alerts",
    "alerte",
    "alertes",
    "info",
    "infos",
    "information",
    "informations",
    "hello",
    "bonjour",
    "news",
    "newsletter",
    "newsletters",
    "mailer",
    "updates",
    "update",
    "team",
    "equipe",
    "service",
    "services",
    "account",
    "accounts",
    "compte",
    "security",
    "securite",
    "digest",
    "automated",
    "auto",
    "bounce",
    "bounces",
    "postmaster",
    "robot",
    "bot",
    "system",
    "community",
    "members",
    "events",
    "calendar",
    "feedback",
    "survey",
    "surveys",
    "enquete",
    "enquetes",
    "learn",
    "weekly",
    "daily",
    "monthly",
    "welcome",
    "bienvenue",
];

const SENDING_SUBDOMAINS: &[&str] = &[
    "email",
    "emails",
    "e",
    "em",
    "m",
    "mail",
    "mailing",
    "mailer",
    "mg",
    "send",
    "notifications",
    "notification",
    "notify",
    "notices",
    "alerts",
    "alertes",
    "reply",
    "bounce",
    "mta",
    "services",
    "accounts",
];

const TRANSACTION_SENDERS: &[&str] = &[
    "receipt",
    "receipts",
    "invoice",
    "invoices",
    "billing",
    "payment",
    "payments",
    "paiement",
    "paiements",
    "facturation",
    "facture",
    "factures",
    "factura",
    "facturas",
    "fattura",
    "fatture",
    "rechnung",
    "rechnungen",
    "factuur",
    "facturen",
    "fatura",
    "order",
    "orders",
    "commande",
    "commandes",
    "bestellung",
    "pedido",
    "pedidos",
    "ordine",
    "ordini",
    "bestelling",
    "encomenda",
    "shipping",
    "shipment",
    "tracking",
    "suivi",
    "livraison",
    "delivery",
    "versand",
    "booking",
    "bookings",
    "reservation",
    "reservations",
    "reservierung",
    "reserva",
    "prenotazioni",
    "boeking",
    "transaction",
    "transactions",
    "transactional",
    "statements",
    "purchase",
    "purchases",
    "ticketing",
    "billetterie",
];

const MARKETING_SENDERS: &[&str] = &[
    "marketing",
    "market",
    "promo",
    "promos",
    "promotion",
    "promotions",
    "deals",
    "deal",
    "offers",
    "offer",
    "offres",
    "offre",
    "sales",
    "vip",
    "soldes",
    "bonsplans",
    "campaign",
    "campaigns",
];

const MARKETING_SUBDOMAINS: &[(&str, i32)] = &[
    ("marketing", 3),
    ("mkt", 3),
    ("promo", 3),
    ("promos", 3),
    ("promotion", 3),
    ("promotions", 3),
    ("deals", 3),
    ("offers", 3),
    ("offres", 3),
    ("campaign", 3),
    ("campaigns", 3),
    ("emailing", 3),
    ("emarketing", 3),
    ("vip", 3),
    ("engage", 3),
    ("newarrival", 3),
    ("news", 2),
    ("newsletter", 2),
    ("newsletters", 2),
    ("info", 2),
    ("infos", 2),
    ("actu", 2),
    ("actus", 2),
    ("inspiration", 2),
];

const GREETING_SENDERS: &[&str] = &[
    "info",
    "infos",
    "informations",
    "hello",
    "bonjour",
    "contact",
    "team",
    "community",
    "members",
    "welcome",
    "club",
    "news",
    "newsletter",
];

const SPAM_TAGS: &[&str] = &[
    "[spam",
    "***spam",
    "*** spam",
    "[suspected spam",
    "[possible spam",
    "spam:",
];

const BOUNCES: &[&str] = &[
    "undelivered mail",
    "undeliverable",
    "delivery status notification",
    "mail delivery failed",
    "delivery failure",
    "delivery has failed",
    "returned mail",
    "failure notice",
    "non remis",
    "non distribuable",
    "echec de la remise",
    "echec de remise",
    "unzustellbar",
    "nicht zustellbar",
    "no se pudo entregar",
    "mancato recapito",
    "onbestelbaar",
    "nao entregue",
    "недоставлен*",
];

const OTP_AND_VERIFICATION: &[&str] = &[
    "verify your",
    "please verify",
    "verify email",
    "verify account",
    "verify it s you",
    "verification code",
    "verification link",
    "verification required",
    "email verification",
    "account verification",
    "identity verification",
    "verifiez votre",
    "verifier votre",
    "verification de votre",
    "code de verification",
    "lien de verification",
    "verification requise",
    "verifizieren sie",
    "verifizierungscode",
    "verifica tu",
    "codigo de verificacion",
    "verifica il tuo",
    "verifica la tua",
    "codice di verifica",
    "verifieer je",
    "verifieer uw",
    "verificatiecode",
    "verifique seu",
    "verifique o seu",
    "codigo de verificacao",
    "код проверки",
    "login code",
    "log in code",
    "sign in code",
    "signin code",
    "access code",
    "security code",
    "one time code",
    "one time password",
    "one time passcode",
    "otp",
    "2fa",
    "mfa",
    "two factor",
    "two step",
    "2 step",
    "code de connexion",
    "code de securite",
    "code d acces",
    "code a usage unique",
    "code temporaire",
    "authentication",
    "authentification",
    "authentifizierung",
    "autenticacion",
    "autenticazione",
    "authenticatie",
    "autenticacao",
    "bestatigungscode",
    "sicherheitscode",
    "anmeldecode",
    "codigo de seguridad",
    "codice di sicurezza",
    "beveiligingscode",
    "codigo de seguranca",
    "код подтверждения",
    "confirm your email",
    "confirm your account",
    "confirm your subscription",
    "confirm your registration",
    "please confirm",
    "confirmez votre",
    "confirmer votre adresse",
    "confirmer votre compte",
    "confirmer votre inscription",
    "bestatigen sie",
    "confirma tu",
    "conferma il tuo",
    "conferma la tua",
    "bevestig je",
    "bevestig uw",
    "confirme seu",
    "confirme o seu",
    "подтвердите",
    "activate your account",
    "activez votre compte",
    "activer votre compte",
    "password*",
    "passwort*",
    "mot de passe",
    "mots de passe",
    "contrasena*",
    "senha",
    "wachtwoord",
    "пароль*",
    "reinitialis*",
    "reset your",
    "magic link",
    "secure link",
    "sign in link",
    "login link",
    "lien securise",
    "lien de connexion",
    "anmeldelink",
    "enlace de inicio de sesion",
    "link di accesso",
    "inloglink",
    "ссылка для входа",
];

const SECURITY_ALERTS: &[&str] = &[
    "security alert",
    "alerte de securite",
    "alerte securite",
    "sicherheitswarnung",
    "sicherheitshinweis",
    "alerta de seguridad",
    "avviso di sicurezza",
    "beveiligingsmelding",
    "alerta de seguranca",
    "оповещение о безопасности",
    "new login",
    "new sign in",
    "new signin",
    "nouvelle connexion",
    "neue anmeldung",
    "nuevo inicio de sesion",
    "nuovo accesso",
    "nieuwe aanmelding",
    "novo login",
    "новый вход",
    "new device",
    "nouvel appareil",
    "neues gerat",
    "nuevo dispositivo",
    "nuovo dispositivo",
    "nieuw apparaat",
    "novo dispositivo",
    "новое устройство",
    "trusted device",
    "appareil de confiance",
    "registered to your",
    "unusual activity",
    "unusual sign in",
    "suspicious",
    "activite inhabituelle",
    "connexion inhabituelle",
    "activite suspecte",
    "connexion suspecte",
    "verdachtige",
    "sospechos*",
    "sospett*",
    "suspeit*",
    "подозрительн*",
    "account locked",
    "account suspended",
    "compte bloque",
    "compte verrouille",
    "compte suspendu",
];

const CODE_WORDS: &[&str] = &["code", "codigo", "codice", "код", "pin", "otp"];

const TRANSACTIONS: &[&str] = &[
    "order confirmation",
    "order confirmed",
    "confirmation de commande",
    "commande confirmee",
    "bestellbestatigung",
    "confirmacion de pedido",
    "conferma d ordine",
    "conferma ordine",
    "orderbevestiging",
    "confirmacao de encomenda",
    "подтверждение заказа",
    "receipt*",
    "votre recu",
    "recu d achat",
    "recu de paiement",
    "recu de commande",
    "recu de transaction",
    "recu fiscal",
    "recus fiscaux",
    "quittung",
    "kassenbon",
    "recibo*",
    "ricevuta",
    "ontvangstbewijs",
    "чек",
    "invoice*",
    "facture*",
    "factura*",
    "fattura*",
    "factuur",
    "facturen",
    "fatura*",
    "rechnung*",
    "счет",
    "счета",
    "your statement",
    "account statement",
    "bank statement",
    "card statement",
    "statement is",
    "releve*",
    "kontoauszug",
    "extracto",
    "estratto conto",
    "afschrift",
    "extrato",
    "выписк*",
    "payment*",
    "paiement*",
    "zahlung*",
    "pago",
    "pagos",
    "pagamento*",
    "betaling*",
    "оплат*",
    "платеж*",
    "refund*",
    "rembours*",
    "erstattung",
    "ruckerstattung",
    "reembolso*",
    "rimborso",
    "terugbetaling",
    "возврат*",
    "transaction*",
    "virement",
    "prelevement",
    "uberweisung",
    "transferencia",
    "bonifico",
    "overschrijving",
    "payout",
    "paid",
    "paye",
    "payee",
    "bezahlt",
    "pagado",
    "pagato",
    "betaald",
    "shipped",
    "shipment",
    "expedi*",
    "versandt",
    "verschickt",
    "enviado",
    "spedit*",
    "verzonden",
    "despachad*",
    "отправлен*",
    "delivered",
    "livree",
    "geliefert",
    "zugestellt",
    "entregado",
    "consegnat*",
    "bezorgd",
    "geleverd",
    "entregue",
    "доставлен*",
    "out for delivery",
    "en cours de livraison",
    "in zustellung",
    "en reparto",
    "in consegna",
    "colis",
    "parcel",
    "paket",
    "paquete",
    "pacco",
    "pakket",
    "посылк*",
    "tracking number",
    "numero de suivi",
    "suivi de colis",
    "suivi de commande",
    "suivi de livraison",
    "sendungsverfolgung",
    "numero de seguimiento",
    "numero di tracciamento",
    "track your",
    "suivez votre",
    "booking*",
    "reservation*",
    "buchung*",
    "reservierung*",
    "reserva*",
    "prenotazion*",
    "boeking*",
    "бронир*",
    "ticket*",
    "billet*",
    "eticket",
    "e ticket",
    "boarding pass",
    "carte d embarquement",
    "bordkarte",
    "tarjeta de embarque",
    "carta d imbarco",
    "instapkaart",
    "cartao de embarque",
    "посадочн*",
    "itinerary",
    "itineraire",
    "reiseplan",
    "itinerario",
    "reisschema",
    "flight confirmation",
    "confirmation de vol",
];

const TRANSACTIONS_WEAK: &[&str] = &[
    "order",
    "orders",
    "ordered",
    "commande",
    "commandes",
    "bestellung",
    "bestellt",
    "pedido",
    "pedidos",
    "ordine",
    "bestelling",
    "encomenda",
    "заказ*",
    "purchase*",
    "achat*",
    "kauf",
    "einkauf",
    "compra*",
    "acquisto",
    "aankoop",
    "покупк*",
    "subscription*",
    "your plan",
    "your new plan",
    "votre plan",
    "votre nouveau plan",
    "abonnement*",
    "suscripcion*",
    "abbonamento",
    "assinatura",
    "подписк*",
    "renew*",
    "renouvel*",
    "verlangerung",
    "renovacion",
    "rinnovo",
    "verlenging",
    "renovacao",
    "продлен*",
    "membership",
    "adhesion",
    "mitgliedschaft",
    "membresia",
    "lidmaatschap",
    "delivery",
    "deliveries",
    "livraison*",
    "lieferung",
    "envio",
    "entrega*",
    "consegna",
    "levering",
    "bezorging",
    "доставк*",
    "shipping",
    "versand",
    "spedizione",
    "verzending",
    "trip",
    "trips",
    "ride",
    "rides",
    "voyage",
    "sejour",
    "trial",
    "flight",
    "flights",
    "vol",
    "flug",
    "vuelo",
    "volo",
    "vlucht",
    "voo",
    "рейс",
];

const POSSESSIVES: &[&str] = &[
    "your", "votre", "vos", "ton", "ta", "tes", "dein*", "ihr", "ihre", "ihren", "ihrer", "ihres",
    "su", "sus", "tu", "tus", "tuo", "tua", "tuoi", "tue", "uw", "jouw", "seu", "sua", "seus",
    "suas", "ваш*", "твой", "твоя", "твои",
];

const NEWSLETTERS: &[&str] = &[
    "news",
    "newsletter*",
    "digest",
    "recap",
    "roundup",
    "this week in",
    "cette semaine",
    "edition",
];

const PROMOTIONS: &[&str] = &[
    "sale",
    "sales",
    "promo*",
    "discount*",
    "coupon*",
    "deal",
    "deals",
    "offer",
    "offers",
    "limited time",
    "last chance",
    "ends tonight",
    "ends soon",
    "today only",
    "free",
    "freebie*",
    "save",
    "savings",
    "black friday",
    "cyber monday",
    "new arrivals",
    "new collection",
    "exclusive*",
    "giveaway",
    "bonus",
    "reward*",
    "early access",
    "clearance",
    "gift*",
    "win",
    "soldes",
    "offre*",
    "offert*",
    "reduc*",
    "remise*",
    "rabais",
    "prix reduit*",
    "petits prix",
    "gratuit*",
    "bon plan*",
    "bons plans",
    "vente privee",
    "ventes privees",
    "derniere chance",
    "derniers jours",
    "dernier jour",
    "french days",
    "exclusi*",
    "nouveaute*",
    "nouvelle collection",
    "decouvrez",
    "economisez",
    "profitez",
    "jusqu a",
    "cadeau*",
    "concours",
    "gagnez",
    "a gagner",
    "parrain*",
    "angebot*",
    "rabatt*",
    "gutschein*",
    "nur heute",
    "kostenlos*",
    "gratis",
    "sparen",
    "exklusiv*",
    "schnappchen",
    "neuheit*",
    "oferta*",
    "descuento*",
    "rebaja*",
    "envio gratis",
    "ahorra",
    "regalo*",
    "novedad*",
    "offerta*",
    "offerte",
    "sconto*",
    "sconti",
    "saldi",
    "risparmia",
    "esclusiv*",
    "novita",
    "aanbieding*",
    "korting*",
    "uitverkoop",
    "bespaar*",
    "desconto*",
    "promocao",
    "promocoes",
    "economize",
    "brinde",
    "novidade*",
    "скидк*",
    "распродаж*",
    "акци*",
    "бесплатн*",
    "выгод*",
    "подарок*",
];

fn fold(text: &str) -> String {
    text.chars()
        .flat_map(char::to_lowercase)
        .map(|character| match character {
            'à' | 'â' | 'ä' | 'á' | 'ã' | 'å' => 'a',
            'ç' => 'c',
            'é' | 'è' | 'ê' | 'ë' => 'e',
            'î' | 'ï' | 'í' | 'ì' => 'i',
            'ñ' => 'n',
            'ô' | 'ö' | 'ó' | 'ò' | 'õ' => 'o',
            'ù' | 'û' | 'ü' | 'ú' => 'u',
            'ÿ' => 'y',
            'ё' => 'е',
            other => other,
        })
        .collect()
}

fn words(text: &str) -> Vec<&str> {
    text.split(|character: char| !character.is_alphanumeric())
        .filter(|word| !word.is_empty())
        .collect()
}

fn mentions(words: &[&str], terms: &[&str]) -> bool {
    let matches = |word: &str, part: &str| match part.strip_suffix('*') {
        Some(stem) => word.starts_with(stem),
        None => word == part,
    };
    terms.iter().any(|term| {
        (0..words.len()).any(|start| {
            let mut next = words[start..].iter();
            term.split(' ')
                .all(|part| next.next().is_some_and(|word| matches(word, part)))
        })
    })
}

fn mentions_a_reference(text: &str, words: &[&str]) -> bool {
    let numbered = |marker: &str| {
        text.match_indices(marker).any(|(index, _)| {
            text[index + marker.len()..]
                .trim_start()
                .starts_with(|character: char| character.is_ascii_digit())
        })
    };
    ["#", "n°", "nº", "№"].into_iter().any(numbered)
        || words.iter().any(|word| {
            let digits = word.chars().filter(char::is_ascii_digit).count();
            digits >= 5 || (digits >= 3 && digits < word.chars().count())
        })
}

fn mentions_an_amount(text: &str) -> bool {
    const CURRENCIES: &[char] = &['€', '$', '£', '¥', '₽', '₹'];
    text.char_indices().any(|(index, character)| {
        let after = &text[index + character.len_utf8()..];
        let follows_a_number = text[..index]
            .trim_end()
            .ends_with(|digit: char| digit.is_ascii_digit());
        (character == '%' && follows_a_number)
            || (CURRENCIES.contains(&character)
                && (follows_a_number
                    || after
                        .trim_start()
                        .starts_with(|digit: char| digit.is_ascii_digit())))
    })
}

fn mentions_an_emoji(text: &str) -> bool {
    text.chars().any(|character| {
        matches!(character as u32, 0x1F000..=0x1FAFF | 0x2300..=0x23FF | 0x2600..=0x27BF | 0x2B00..=0x2BFF | 0xFE0F)
    })
}

fn quotes_content(text: &str) -> bool {
    const REPLIES: &[&str] = &[
        "re:", "re :", "fwd:", "fw:", "tr:", "tr :", "aw:", "wg:", "rv:", "r:",
    ];
    let trimmed = text.trim_start();
    REPLIES.iter().any(|prefix| trimmed.starts_with(prefix))
        || text.split('[').skip(1).any(|tag| {
            tag.split_once(']')
                .is_some_and(|(inside, _)| inside.contains('/'))
        })
}

fn mentions_a_code(text: &str, words: &[&str]) -> bool {
    mentions(words, CODE_WORDS)
        && !mentions(words, PROMOTIONS)
        && !mentions_an_amount(text)
        && words.iter().any(|word| {
            (4..=8).contains(&word.len())
                && word.bytes().all(|byte| byte.is_ascii_digit())
                && !(word.len() == 4 && (word.starts_with("19") || word.starts_with("20")))
        })
}

pub fn is_burst_bypass_subject(subject: Option<&str>) -> bool {
    let text = fold(subject.unwrap_or_default());
    if text.is_empty() {
        return false;
    }
    let subject_words = words(&text);
    mentions(&subject_words, OTP_AND_VERIFICATION)
        || mentions(&subject_words, SECURITY_ALERTS)
        || mentions_a_code(&text, &subject_words)
}

pub(crate) fn is_automated_sender(sender: Option<&str>, signals: SendingSignals) -> bool {
    if signals.bulk || signals.automated || signals.marketing || signals.one_click {
        return true;
    }
    let sender = fold(sender.unwrap_or_default());
    let (local_part, domain) = sender.rsplit_once('@').unwrap_or((sender.as_str(), ""));
    let local = words(local_part);
    let joined = local.concat();
    let labels: Vec<&str> = domain.split('.').collect();
    let subdomain: Vec<&str> = labels[..labels.len().saturating_sub(2)]
        .iter()
        .flat_map(|label| words(label))
        .collect();
    let named = |names: &[&str]| local.iter().any(|word| names.contains(word));
    let labelled = |names: &[&str]| subdomain.iter().any(|word| names.contains(word));

    named(TRANSACTION_SENDERS)
        || labelled(TRANSACTION_SENDERS)
        || named(MARKETING_SENDERS)
        || NO_REPLY.iter().any(|name| joined.contains(name))
        || joined == "mailerdaemon"
        || named(PROGRAM_SENDERS)
        || labelled(SENDING_SUBDOMAINS)
        || labelled(PROGRAM_SENDERS)
}

pub fn detect_bypass_signals(subject: Option<&str>) -> BypassSignals {
    let text = fold(subject.unwrap_or_default());
    if quotes_content(&text) {
        return BypassSignals::default();
    }
    let subject = words(&text);
    BypassSignals {
        otp_code: mentions(&subject, OTP_AND_VERIFICATION) || mentions_a_code(&text, &subject),
        security_alert: mentions(&subject, SECURITY_ALERTS),
        ..BypassSignals::default()
    }
}

pub fn classify(sender: Option<&str>, subject: Option<&str>, signals: SendingSignals) -> Category {
    let sender = fold(sender.unwrap_or_default());
    let (local_part, domain) = sender.rsplit_once('@').unwrap_or((sender.as_str(), ""));
    let local = words(local_part);
    let joined = local.concat();
    let labels: Vec<&str> = domain.split('.').collect();
    let subdomain: Vec<&str> = labels[..labels.len().saturating_sub(2)]
        .iter()
        .flat_map(|label| words(label))
        .collect();
    let named = |names: &[&str]| local.iter().any(|word| names.contains(word));
    let labelled = |names: &[&str]| subdomain.iter().any(|word| names.contains(word));

    let text = fold(subject.unwrap_or_default());
    let subject = words(&text);

    if SPAM_TAGS
        .iter()
        .any(|tag| text.trim_start().starts_with(tag))
    {
        return Category::Promotions;
    }
    let sends_transactions = named(TRANSACTION_SENDERS) || labelled(TRANSACTION_SENDERS);
    let sells = named(MARKETING_SENDERS);
    let program = signals.bulk
        || signals.automated
        || signals.marketing
        || signals.one_click
        || sends_transactions
        || sells
        || NO_REPLY.iter().any(|name| joined.contains(name))
        || joined == "mailerdaemon"
        || named(PROGRAM_SENDERS)
        || labelled(SENDING_SUBDOMAINS)
        || labelled(PROGRAM_SENDERS);
    if !program {
        return Category::Primary;
    }
    if joined == "mailerdaemon" || named(&["postmaster"]) || mentions(&subject, BOUNCES) {
        return Category::Primary;
    }
    let is_discussion_thread = quotes_content(&text);
    if !is_discussion_thread
        && (mentions(&subject, OTP_AND_VERIFICATION)
            || mentions(&subject, SECURITY_ALERTS)
            || mentions_a_code(&text, &subject))
    {
        return Category::Primary;
    }
    if sends_transactions {
        return Category::Transactions;
    }
    if is_discussion_thread {
        return Category::Updates;
    }

    let mut promotion = 0;
    let marketing_subdomain = *MARKETING_SUBDOMAINS
        .iter()
        .filter(|(label, _)| subdomain.contains(label))
        .map(|(_, weight)| weight)
        .max()
        .unwrap_or(&0);
    let has_promo_signal = signals.marketing
        || sells
        || marketing_subdomain > 0
        || mentions(&subject, PROMOTIONS)
        || mentions_an_amount(&text);
    if signals.marketing || sells {
        promotion += 3;
    }
    promotion += marketing_subdomain;
    if mentions(&subject, PROMOTIONS) {
        promotion += 2;
    }
    if mentions_an_amount(&text) {
        promotion += 2;
    }
    if mentions_an_emoji(&text) {
        promotion += 1;
    }
    if text.contains(['!', '¡']) {
        promotion += 1;
    }
    if signals.one_click {
        promotion += 1;
    }
    if signals.bulk && named(GREETING_SENDERS) {
        promotion += 1;
    }

    let mut transaction = 0;
    if !mentions(&subject, NEWSLETTERS) {
        if mentions(&subject, TRANSACTIONS) {
            transaction += 2;
        }
        if mentions(&subject, TRANSACTIONS_WEAK) {
            transaction += 1;
        }
        if transaction > 0 && mentions(&subject, POSSESSIVES) {
            transaction += 1;
        }
        if transaction > 0 && mentions_a_reference(&text, &subject) {
            transaction += 1;
        }
    }

    if transaction >= 2 && transaction >= promotion {
        Category::Transactions
    } else if promotion >= 3 && (has_promo_signal || promotion >= 4) {
        Category::Promotions
    } else {
        Category::Updates
    }
}

/// Vendor-agnostic identity for an automated or mailing-list email stream.
#[derive(Debug, Clone, PartialEq, Eq, Hash)]
pub struct StreamIdentity {
    pub key: String,
    pub label: String,
}

/// Normalizes an RFC 2919 `List-Id` or `Mailing-List` header value into a stable key and readable label.
fn parse_list_header(raw: &str) -> Option<StreamIdentity> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return None;
    }
    let (display_part, id_part) = if let Some(start) = trimmed.find('<') {
        let rest = &trimmed[start + 1..];
        let end = rest.find('>').unwrap_or(rest.len());
        let before = trimmed[..start].trim().trim_matches('"').trim();
        (before, rest[..end].trim())
    } else {
        ("", trimmed)
    };
    let normalized_id: String = id_part
        .chars()
        .filter(|c| !c.is_whitespace())
        .flat_map(char::to_lowercase)
        .collect();
    let cleaned_id = normalized_id
        .trim_start_matches("list:")
        .trim_matches(|c: char| c == '<' || c == '>' || c == ';')
        .to_owned();
    if cleaned_id.is_empty() {
        return None;
    }
    let label = if !display_part.is_empty() {
        display_part.to_owned()
    } else {
        // Turn "builds.lists.example.org" or "alerts@lists.example.org" into a calm label
        let head = cleaned_id
            .split(['@', '.'])
            .find(|segment| !segment.is_empty() && *segment != "lists" && *segment != "mail")
            .unwrap_or(&cleaned_id);
        humanize_token(head)
    };
    Some(StreamIdentity {
        key: format!("list:{cleaned_id}"),
        label,
    })
}

fn humanize_token(token: &str) -> String {
    let words: Vec<String> = token
        .split(|c: char| !c.is_alphanumeric())
        .filter(|part| !part.is_empty())
        .map(|part| {
            let mut chars = part.chars();
            match chars.next() {
                Some(first) => first.to_uppercase().collect::<String>() + chars.as_str(),
                None => String::new(),
            }
        })
        .collect();
    if words.is_empty() {
        token.to_owned()
    } else {
        words.join(" ")
    }
}

/// Extracts an optional generic subject prefix stem such as `[ci]` or `Pipeline:` while ignoring reply/forward prefixes.
fn generic_subject_prefix_stem(subject: Option<&str>) -> Option<String> {
    let raw = subject?.trim();
    if raw.is_empty() {
        return None;
    }
    let folded = fold(raw);
    if quotes_content(&folded) {
        return None;
    }
    if let Some(rest) = raw.strip_prefix('[')
        && let Some((inside, _)) = rest.split_once(']')
    {
        let stem = inside.trim();
        if !stem.is_empty() && stem.len() <= 32 && !stem.chars().all(|c| c.is_ascii_digit()) {
            let normalized: String = fold(stem)
                .chars()
                .map(|c| if c.is_alphanumeric() { c } else { '-' })
                .collect();
            let normalized = normalized.trim_matches('-').to_owned();
            if normalized.len() >= 2 {
                return Some(normalized);
            }
        }
    }
    if let Some((prefix, _)) = raw.split_once(':') {
        let trimmed_prefix = prefix.trim();
        let word_count = trimmed_prefix.split_whitespace().count();
        if (1..=3).contains(&word_count)
            && trimmed_prefix.len() <= 24
            && !trimmed_prefix.chars().any(|c| c.is_ascii_digit())
        {
            let normalized: String = fold(trimmed_prefix)
                .chars()
                .map(|c| if c.is_alphanumeric() { c } else { '-' })
                .collect();
            let normalized = normalized.trim_matches('-').to_owned();
            if normalized.len() >= 3 {
                return Some(normalized);
            }
        }
    }
    None
}

/// Derives a vendor-agnostic `StreamIdentity` using standard mail signals in priority order:
/// 1. RFC `List-Id` or `Mailing-List` header
/// 2. Normalized sender address or domain combined with `SendingSignals` (`bulk`, `automated`,
///    `marketing`, `one_click`) or generic automated local-part/subdomain tokens
///    (`NO_REPLY`, `PROGRAM_SENDERS`, `SENDING_SUBDOMAINS`, `TRANSACTION_SENDERS`, `MARKETING_SENDERS`),
///    optionally refined by a generic subject prefix stem.
///
/// Zero vendor names or domain allowlists are used.
pub fn derive_stream_identity(
    list_id: Option<&str>,
    sender_email: Option<&str>,
    sender_name: Option<&str>,
    subject: Option<&str>,
    signals: SendingSignals,
) -> Option<StreamIdentity> {
    // Priority 1: RFC List-Id / Mailing-List header
    if let Some(header) = list_id
        && let Some(identity) = parse_list_header(header)
    {
        return Some(identity);
    }

    // Priority 2: Normalized sender address/domain + SendingSignals / generic program sender signals
    let raw_sender = sender_email?.trim();
    if raw_sender.is_empty() {
        return None;
    }
    let normalized_sender = fold(raw_sender);
    let (local_part, domain) = normalized_sender.rsplit_once('@')?;
    let domain = domain.trim();
    if domain.is_empty() {
        return None;
    }
    let local_words = words(local_part);
    let joined_local = local_words.concat();
    let domain_labels: Vec<&str> = domain.split('.').collect();
    let subdomain_words: Vec<&str> = domain_labels[..domain_labels.len().saturating_sub(2)]
        .iter()
        .flat_map(|label| words(label))
        .collect();
    let named = |names: &[&str]| local_words.iter().any(|word| names.contains(word));
    let labelled = |names: &[&str]| subdomain_words.iter().any(|word| names.contains(word));

    let has_automated_signal = signals.bulk
        || signals.automated
        || signals.marketing
        || signals.one_click
        || NO_REPLY.iter().any(|name| joined_local.contains(name))
        || named(PROGRAM_SENDERS)
        || named(TRANSACTION_SENDERS)
        || named(MARKETING_SENDERS)
        || labelled(SENDING_SUBDOMAINS)
        || labelled(PROGRAM_SENDERS);

    if !has_automated_signal {
        return None;
    }

    // Strip ephemeral plus-addressing tags (e.g. notifications+12345@domain -> notifications@domain)
    let canonical_local = local_part
        .split_once('+')
        .map_or(local_part, |(base, _)| base);
    let base_key = if canonical_local.is_empty() {
        domain.to_owned()
    } else {
        format!("{canonical_local}@{domain}")
    };

    // Priority 3: Optional generic subject prefix stem
    let stem = generic_subject_prefix_stem(subject);
    let key = match &stem {
        Some(prefix) => format!("stream:{base_key}:{prefix}"),
        None => format!("stream:{base_key}"),
    };

    let clean_sender_name = sender_name
        .map(str::trim)
        .filter(|name| !name.is_empty() && !name.contains('@'));
    let label = match (clean_sender_name, &stem) {
        (Some(name), Some(prefix)) => {
            let folded_name = fold(name);
            if folded_name.contains(prefix) {
                name.to_owned()
            } else {
                format!("{name} · {}", humanize_token(prefix))
            }
        }
        (Some(name), None) => name.to_owned(),
        (None, Some(prefix)) => humanize_token(prefix),
        (None, None) => {
            let root_label = if domain_labels.len() >= 2 {
                domain_labels[domain_labels.len() - 2]
            } else {
                domain
            };
            humanize_token(root_label)
        }
    };

    Some(StreamIdentity { key, label })
}

/// Returns true if the subject or preview indicates a time-sensitive security alert,
/// verification code, or OTP that must never be collapsed into a burst bundle.
pub fn is_burst_bypass_subject_or_preview(subject: Option<&str>, preview: Option<&str>) -> bool {
    let check_text = |raw: &str| -> bool {
        let folded = fold(raw);
        let tokens = words(&folded);
        if mentions(&tokens, OTP_AND_VERIFICATION)
            || mentions(&tokens, SECURITY_ALERTS)
            || mentions_a_code(&folded, &tokens)
        {
            return true;
        }
        false
    };
    if let Some(subj) = subject
        && check_text(subj)
    {
        return true;
    }
    if let Some(prev) = preview
        && check_text(prev)
    {
        return true;
    }
    false
}

#[cfg(test)]
#[path = "../../../tests/mail_model/category.rs"]
mod tests;
