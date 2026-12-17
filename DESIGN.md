# PureMail Design System — Things 3 × PureMail (Tactile Paper-on-Tray)

PureMail adopts a **Things 3–inspired tactile paper-on-tray aesthetic** built on Material 3 Expressive Compose primitives: airy off-white and deep cool-slate trays, crisp elevated paper cards, subtle hairline rules, surgical micro-accents (**Inbox Blue**, **Today Yellow**, **Verified Teal**), and zero visual clutter.

---

## 1. Visual Philosophy & Anti-Patterns

### Core Principles
1. **Airy Paper-on-Tray Depth**:
   - **Light Mode**: Crisp `#FFFFFF` elevated paper cards on a cool, calm `#F5F6F8` tray canvas with `1.dp` `#E4E7EC` hairlines and whisper-soft `1.dp–2.dp` diffuse shadow elevation.
   - **Dark Mode**: Deep cool slate `#1B1F25` tray canvas with `#242932` elevated slate paper cards and crisp `#313844` hairlines (never harsh pure black unless the user explicitly enables Pure Dark).
2. **Surgical Micro-Accents (92% Neutral)**:
   - **Inbox Blue (`#2D7FF9` Light / `#4C96FF` Dark)** — primary CTAs, signature circular Magic Plus (`+`) compose FAB, unread dots, active selections, section headings.
   - **Today Yellow (`#E6A800` Light / `#FFC933` Dark)** — starred/VIP messages and Today focus markers.
   - **Verified Teal (`#219A8F` Light / `#3CC2B5` Dark)** — one-tap OTP verification pills, verified/TLS badges, checked-off/done states.
3. **Calm, Jargon-Free Guidance**: Main credential forms stay minimal and familiar (generic `密码` / `Password` field, silent Google App Password space-stripping). Setup steps and direct provider URLs live in an on-demand `?` `ModalBottomSheet`.
4. **Generous Breathing Room**: Separate sections with `20.dp–24.dp` rhythm and crisp `1.dp` hairlines rather than heavy borders or nested cards.

### Explicit Anti-Patterns (Do Not Introduce)
- **No `<hr>` / row-by-row horizontal dividers**: Never place `HorizontalDivider` / `EditorialHairline` rules between Inbox rows, Search results, Drawer sections, Thread headers, or Onboarding blocks. Separate content with **generous whitespace and paper-on-tray surface contrast** instead (only whisper-quiet `0.5.dp` `alpha = 0.08f–0.10f` separators inside dense Compose header fields when strictly needed).
- **No heavy card outlines**: In Light mode, `#FFFFFF` paper + `1.5.dp` soft shadow on `#F5F6F8` tray requires **no border (`null`)**. In Dark mode, card edges use a whisper-quiet `0.5.dp` border (`onSurface` at `alpha = 0.10f` max).
- **No double-boxed cards**: Never nest an elevated card inside another card of the same visual weight.
- **No hardcoded rainbow brand colors**: All 7 provider marks (`ic_provider_*.xml`) are monochrome vectors tinted dynamically via `MaterialTheme.colorScheme`.
- **No raw text monograms**: Never use plain text letters (`"G"`, `"Q"`, `"163"`, `"M"`, `"iC"`) as provider badges.
- **No walls of helper text on primary forms**: Defer setup guides and external links to `ProviderHelpBottomSheet`.

---

## 2. Color Tokens (Light & Dark)

Defined in `app/src/main/java/top/xihale/puremail/theme/Color.kt` & `Theme.kt`. The signature Things 3 palette is the default (`dynamicColor = false`), while users may optionally enable Android 12+ Material You Dynamic Color in **Settings → Appearance**.

| Role | Material 3 Token | Light Mode | Dark Mode | Usage |
| :--- | :--- | :--- | :--- | :--- |
| **Tray Canvas** | `background` / `surface` | `#F5F6F8` | `#1B1F25` | Screen backdrop, inbox tray, grouped settings canvas |
| **Elevated Paper** | `surfaceContainerLowest` / `surfaceContainerLow` | `#FFFFFF` | `#242932` | Elevated cards, search bar, `SectionCard`, form fills, reader sheet |
| **Subtle Well** | `surfaceContainer` / `surfaceContainerHigh` | `#ECEFF3` | `#2C323D` | Icon squircle wells, secondary strips, filter pills |
| **Hairline Border** | `outlineVariant` | `#E4E7EC` | `#313844` | Card strokes, inset list dividers, input unfocused borders |
| **Primary Ink** | `onSurface` / `onBackground` | `#1C2129` | `#F2F4F8` | Headlines, unread subjects, primary reading body |
| **Secondary Ink** | `onSurfaceVariant` | `#667085` | `#9AA3B2` | Read subjects, metadata, snippets, subtitles |
| **Inbox Blue** | `primary` | `#2D7FF9` | `#4C96FF` | Primary CTAs, Magic Plus (`+`) FAB, unread dots, focus rings |
| **Inbox Blue Soft** | `primaryContainer` / `onPrimaryContainer` | `#E8F1FF` / `#0B3D91` | `#1E3252` / `#BFD9FF` | Featured Google tile, Step 2 emblem badge, active drawer pill |
| **Verified Teal** | `tertiary` | `#219A8F` | `#3CC2B5` | OTP copy pills, verified TLS badges, done/archived states |
| **Verified Teal Soft** | `tertiaryContainer` / `onTertiaryContainer` | `#E3F5F3` / `#0D4F49` | `#193836` / `#A7EAE3` | OTP verification chip fill, privacy/verified badge wells |
| **Today Yellow** | `ThingsTodayYellowLight` / `ThingsTodayYellowDark` | `#E6A800` | `#FFC933` | Starred threads, VIP markers, Today highlights |
| **Coral Destructive** | `error` / `errorContainer` | `#E54D4D` / `#FDECEC` | `#FF6B6B` / `#4A1F24` | Delete actions and inline error banners only |

---

## 3. Typography & Tabular Numerals

Defined in `theme/Type.kt` with Things 3 editorial tracking overrides in `EditorialStationery.kt`:

| Role | Style & Modifiers | Usage |
| :--- | :--- | :--- |
| **Editorial Display** | `displaySmall` / `headlineLarge`, `FontWeight.SemiBold`, `letterSpacing = (-0.5).sp` | Onboarding 2-line headline (`纯粹、私密的\n原生邮箱`), Step 1 `选择邮箱` |
| **Screen & Provider Title** | `headlineMedium`, `FontWeight.SemiBold`, `letterSpacing = (-0.5).sp` | Settings collapsing header, Step 2 provider header, Thread subject |
| **Micro-Label & Stepper** | `labelSmall`, `letterSpacing = 2.sp`, `fontFeatureSettings = "tnum"`, `FontWeight.Medium` | `PUREMAIL` top-left mark, tabular step counters (`01 / 02`, `02 / 02`) |
| **Row Primary** | `titleMedium` (`Bold` unread / `Medium` read) | Sender names, provider labels, `SectionItem` titles |
| **Body & Reader Copy** | `bodyMedium` (`15.5.sp`, `1.6` line height) | Thread reader body, help steps, compose editor |
| **Meta & OTP** | `labelMedium`, `fontFeatureSettings = "tnum"` | Timestamps, attachment sizes, monospace copyable OTP pills |

---

## 4. Elevation, Corner Radius Ladder & Spacing

Aligned with `theme/Shape.kt` and `ui/components/EditorialStationery.kt`:

### Soft Tactile Paper Elevation
- **Tray (Level 0)**: Flat `surface` (`#F5F6F8` / `#1B1F25`).
- **Paper Card (Level 1)**: `surfaceContainerLow` (`#FFFFFF` / `#242932`) with `1.5.dp` `shadowElevation` and **no border** in Light mode (`thingsPaperBorder() == null`); `0.dp` shadow and whisper-quiet `0.5.dp` `onSurface.copy(alpha = 0.10f)` border in Dark mode.
- **Magic Plus (`+`) FAB (Level 2)**: `CircleShape` (`56.dp`), Inbox Blue (`primary` / `onPrimary`), crisp elevated shadow.

### Corner Radius Ladder
- `32.dp` (top only): Flush bottom stationery deck on `OnboardingScreen`.
- `24.dp`: Featured Bento provider tiles (`124.dp` height).
- `20.dp`: Compact Bento tiles (`76.dp`), Custom IMAP/SMTP strip (`64.dp`), `SectionCard` outer corners (`4.dp` inner corners, `2.dp` gap).
- `16.dp`: Tactile `OutlinedTextField`s, inline error/status banners, attachment preview sheets.
- `12.dp`: Tonal icon squircle badges (`40.dp` compact / `44.dp` Step 2 header).
- `CircleShape` (`50%`): Magic Plus (`+`) FAB, `52.dp–56.dp` primary/tonal CTAs, search pill, OTP copy chips, `AccountAvatar`.

### Spacing Grid (`OpenMailboxSpacing`)
- `xs = 4.dp`, `sm = 8.dp`, `md = 12.dp`, `lg = 16.dp`, `xl = 24.dp`, `xxl = 32.dp`, `segmentedGap = 2.dp`.
- Editorial flows (Onboarding, Add Account): `24.dp` horizontal margins.
- Content flows (Inbox, Reader, Settings): `16.dp` horizontal margins, `64.dp` minimum row height.

---

## 5. Iconography System

1. **Brand Seal**: `PureMailLogo` (`ui/components/PureMailLogo.kt`, 2-color dynamic envelope) inside `PureMailSealBadge` (elevated paper squircle with spring entrance on Onboarding, Biometric Lock, and About).
2. **7 Bespoke Monochrome Provider Vectors** (`app/src/main/res/drawable/ic_provider_*.xml`, `24dp × 24dp`, dynamically tinted):
   - `ic_provider_google.xml` (Google G) · `ic_provider_qq.xml` (QQ penguin) · `ic_provider_163.xml` (NetEase 163 envelope/ribbon) · `ic_provider_microsoft.xml` (4-pane window) · `ic_provider_fastmail.xml` (Fastmail wing) · `ic_provider_icloud.xml` (iCloud cloud) · `ic_provider_custom_imap.xml` (IMAP/SMTP server).
   - Wired across `AddAccountScreen`, `MailboxesDrawerContent`, and `AccountsSettingsScreen` via `ProviderEmblemBadge` & `providerIconResForHostOrEmail()`.
3. **System Icons**: Exclusively `Icons.Rounded.*` / `Icons.AutoMirrored.Rounded.*` and clean outlined icons in dense chrome.

---

## 6. Screen & Engine Specifications

- **Onboarding (`OnboardingScreen.kt`)**: Airy tray canvas (`PUREMAIL`, `PureMailSealBadge`, 2-line headline, hairline) + flush `32.dp` elevated paper deck (`56.dp` Inbox Blue pill `添加邮箱` + `52.dp` tonal `从备份恢复`).
- **2-Step Add Account (`AddAccountScreen.kt`)**: Chrome-free header (`Back`, `01 / 02`, `2.dp` Inbox Blue progress hairline) → Step 1 Asymmetric Bento Grid (elevated paper tiles + bespoke vectors) → Step 2 Calm Form (provider emblem + title + `更换`, elevated paper inputs with generic `密码` label, silent Google App Password space-stripping, collapsible `高级设置`, `56.dp` Inbox Blue pill `连接`, `?` `ProviderHelpBottomSheet` with direct `LocalUriHandler` links including `https://myaccount.google.com/apppasswords`).
- **Inbox (`MailboxScreen.kt`, `ThreadRow.kt`, `MailboxesDrawerContent.kt`)**: Airy tray backdrop, elevated paper search pill, Inbox Blue unread dots, Today Yellow stars, Verified Teal icon-only OTP copy chips, and signature circular **Magic Plus (`+`) Inbox Blue FAB**.
- **Thread Reader (`ThreadScreen.kt`, `HtmlBodyWebView.kt`)**: Editorial subject header (`-0.5.sp`), hairline-bordered category/reminder pills, Verified Teal OTP banner, and zero-flicker harmonized `HtmlBodyWebView` (automatically adapts to `#FFFFFF` / `#242932` paper via `MaterialTheme.colorScheme`, `#puremail-body-root` `getBoundingClientRect().height` measurement eliminating height feedback loops, and spacer-table/padding normalization preventing mobile text crush, with CSP `script-src 'none'` strictly enforced).
- **Settings, Push Relay, Backup & Security**: Unified elevated paper `SectionCard`s on the tray, `16.dp` tactile inputs, `52.dp` pill CTAs, `PureMailSealBadge` on Biometric Lock & About, and bespoke provider emblems on Account Management.

---

## 7. Localization (EN / ZH) & Accessibility

- **100% EN == ZH Key Parity**: `app/src/main/res/values/strings.xml` and `values-zh/strings.xml` maintain identical key sets (verified programmatically before every release).
- **Touch Targets & Contrast**: Minimum `48.dp` targets (`52–56.dp` CTAs, `64.dp` rows), WCAG AA contrast on all `on*` pairs, `contentDescription` on interactive controls, and full edge-to-edge `statusBarsPadding()` / `navigationBarsPadding()` / `imePadding()`.
