# PureMail Design System — Things 3 × PureMail (Tactile Paper-on-Tray)

PureMail adopts a **Things 3–inspired tactile paper-on-tray aesthetic** built on Material 3 Expressive Compose primitives: airy off-white and deep cool-slate trays, crisp elevated paper cards, subtle hairline rules, surgical micro-accents (**Inbox Blue**, **Today Yellow**, **Verified Teal**), and zero visual clutter.

---

## 1. Visual Philosophy & Anti-Patterns

### Core Principles
1. **Airy Paper-on-Tray Depth**:
   - **Light Mode**: Crisp `#FFFFFF` elevated paper cards on a cool, calm `#F5F6F8` tray canvas with `1.dp` `#E4E7EC` hairlines and whisper-soft `1.dp–2.dp` diffuse shadow elevation.
   - **Dark Mode**: Deep cool slate `#1B1F25` tray canvas with `#242932` elevated slate paper cards and crisp `#313844` hairlines (never harsh pure black unless the user explicitly enables Pure Dark).
2. **Surgical Micro-Accents (92% Neutral)**:
   - **Inbox Blue (`#1B66D8` Light / `#4C96FF` Dark)** — primary CTAs, signature circular Magic Plus (`+`) compose FAB, unread dots, active selections, section headings.
   - **Today Yellow (`#E6A800` Light / `#FFC933` Dark)** — starred/VIP messages and Today focus markers.
   - **Verified Teal (`#0F766E` Light / `#3CC2B5` Dark)** — one-tap OTP verification pills, verified/TLS badges, checked-off/done states.
3. **Calm, Jargon-Free Guidance**: Main credential forms stay minimal and familiar (generic `密码` / `Password` field, silent Google App Password space-stripping). Setup steps and direct provider URLs live in an on-demand `?` `ModalBottomSheet`.
4. **Generous Breathing Room**: Separate sections with `20.dp–24.dp` rhythm and crisp `1.dp` hairlines rather than heavy borders or nested cards.

### Explicit Anti-Patterns (Do Not Introduce)
- **No `<hr>` / row-by-row horizontal dividers**: Never place `HorizontalDivider` / `EditorialHairline` rules between Inbox rows, Search results, Drawer sections, Thread headers, or Onboarding blocks. Separate content with **generous whitespace and paper-on-tray surface contrast** instead (only whisper-quiet `EditorialHairline(subtle = true)` `0.5.dp` `alpha = 0.06f` inside dense Compose headers, expanded metadata cards, or backup summary cards when strictly needed).
- **No heavy card outlines**: In Light mode, `#FFFFFF` paper + `1.5.dp` soft shadow on `#F5F6F8` tray requires **no border (`null`)**. In Dark mode, card edges use a whisper-quiet `0.5.dp` border (`onSurface` at `alpha = 0.10f` max).
- **No double-boxed cards**: Never nest an elevated card inside another card of the same visual weight.
- **No inverted dark-mode surfaces**: Never place `surfaceContainerLow` rows inside a `surfaceContainerHigh` `ModalBottomSheet` or `AlertDialog` (causes sunken black holes in Dark & Pure Dark mode). Always use `thingsSheetContainerColor()` + `thingsSheetItemContainerColor()` and `thingsDialogContainerColor()`.
- **No M3 minimum-touch-target row inflation**: Never place `IconButton` or `AssistChip` inside a tight multi-line text `Row`, where `LocalMinimumInteractiveComponentSize` (`48.dp`) silently inflates line gaps. Keep trailing icon buttons as siblings of the text `Column`.
- **No orphan action pills in reader chrome**: Keep infrequent actions (e.g., sender categorization) in overflow menus or contextual expanded metadata cards rather than floating standalone capsules between the subject and sender.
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
| **Inbox Blue** | `primary` | `#1B66D8` | `#4C96FF` | Primary CTAs, Magic Plus (`+`) FAB, unread dots, focus rings |
| **Inbox Blue Soft** | `primaryContainer` / `onPrimaryContainer` | `#E8F1FF` / `#0B3D91` | `#1E3252` / `#BFD9FF` | Featured Google tile, Step 2 emblem badge, active drawer pill |
| **Verified Teal** | `tertiary` | `#0F766E` | `#3CC2B5` | OTP copy pills, verified TLS badges, done/archived states |
| **Verified Teal Soft** | `tertiaryContainer` / `onTertiaryContainer` | `#E3F5F3` / `#0D4F49` | `#193836` / `#A7EAE3` | OTP verification chip fill, privacy/verified badge wells |
| **Today Yellow** | `ThingsTodayYellowLight` / `ThingsTodayYellowDark` | `#E6A800` | `#FFC933` | Starred threads, VIP markers, Today highlights |
| **Coral Destructive** | `error` / `errorContainer` | `#CC3333` / `#FDECEC` | `#FF6B6B` / `#4A1F24` | Delete actions and inline error banners only |

### Pure Dark (OLED) Neutral Surface Ladder
When Pure Dark is enabled (`Theme.kt` & `OpenMailboxPureDarkColorScheme` in `Color.kt`), surface containers step monotonically through neutral OLED charcoal so they harmonize with both the default palette and Material You Dynamic Color without blue cast:
- `background` / `surface` / `surfaceContainerLowest`: `#000000`
- `surfaceContainerLow`: `#111214` (elevated cards, dialogs, bottom sheets)
- `surfaceContainer`: `#191B1E` (items inside bottom sheets, unselected tonal pills)
- `surfaceContainerHigh`: `#212428` (floating toolbars, active secondary wells)
- `surfaceContainerHighest`: `#2A2D32` (highest interactive tracks)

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
- **Tray (Level 0)**: Flat `surface` (`#F5F6F8` / `#1B1F25` / `#000000` Pure Dark).
- **Paper Card (Level 1)**: `surfaceContainerLow` (`#FFFFFF` / `#242932` / `#111214`) with `1.5.dp` `shadowElevation` and **no border** in Light mode (`thingsPaperBorder() == null`); `0.dp` shadow and whisper-quiet `0.5.dp` `onSurface.copy(alpha = 0.10f)` border in Dark & Pure Dark mode.
- **Modal Bottom Sheets**: `StationerySheetShape` (`28.dp` top corners) with `thingsSheetContainerColor()` (Light `surface` tray / Dark & Pure Dark `surfaceContainerLow`) and item cards on `thingsSheetItemContainerColor()` (Light `surfaceContainerLowest` `#FFFFFF` / Dark & Pure Dark `surfaceContainer` + `thingsPaperBorder()` + `thingsPaperShadowElevation()`).
- **Modal Dialogs (`AlertDialog` / `ConfirmDialog`)**: `MaterialTheme.shapes.extraLarge` (`28.dp`) on `thingsDialogContainerColor()` (Light `surfaceContainerLowest` `#FFFFFF` / Dark & Pure Dark `surfaceContainerLow`), `headlineSmall` titles, `CircleShape` pill buttons, and `StationeryInputShape` + `stationeryTextFieldColors()` for any embedded inputs.
- **Magic Plus (`+`) FAB (Level 2)**: `CircleShape` (`56.dp`), Inbox Blue (`primary` / `onPrimary`), crisp elevated shadow.

### Corner Radius Ladder
- `32.dp` (top only): Flush bottom stationery deck on `OnboardingScreen`.
- `28.dp`: Modal bottom sheets (`StationerySheetShape`, top only) and modal dialogs (`MaterialTheme.shapes.extraLarge`).
- `24.dp`: Featured Bento provider tiles (`124.dp` height).
- `20.dp`: Compact Bento tiles (`76.dp`), Custom IMAP/SMTP strip (`64.dp`), `SectionCard` outer corners (`4.dp` inner corners, `2.dp` gap).
- `16.dp` (`StationeryInputShape`): Tactile `OutlinedTextField`s, collapsed thread message cards, expanded sender details cards, `CalendarInviteCard`, bottom-sheet item cards, attachment preview sheets.
- `12.dp` (`StationeryIconBadgeShape`): Tonal icon squircle badges (`40.dp` compact / `44.dp` Step 2 header), compact inline utility strips (blocked remote images, unsubscribe).
- `CircleShape` (`50%`): Magic Plus (`+`) FAB, `52.dp–56.dp` primary/tonal CTAs, dialog action buttons, search pills (`MailboxScreen` & `SearchScreen`), OTP copy chips, reminder pills, `AccountAvatar`.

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
- **Inbox & Search (`MailboxScreen.kt`, `SearchScreen.kt`, `ThreadRow.kt`, `MailboxesDrawerContent.kt`)**: Airy tray backdrop, unified `56.dp` elevated paper search pill (`surfaceContainerLow` + `thingsPaperBorder()` + `thingsPaperShadowElevation()`), Inbox Blue unread dots, Today Yellow stars, Verified Teal icon-only OTP copy chips, and signature circular **Magic Plus (`+`) Inbox Blue FAB**.
- **Thread Reader (`ThreadScreen.kt`, `CalendarInviteCard.kt`, `NativeHtmlBody.kt`, `HtmlBodyWebView.kt`)**: Clean editorial subject (`-0.5.sp`) + Today Yellow star (Verified Teal Soft reminder pill shown only when active; no standalone category pill), 2-line sender row with top-aligned tabular date and trailing view-options button outside the text column, `16.dp` elevated paper expanded sender details card (`52.dp` label column, de-duplicated addresses, tabular date, subtle hairline-separated `设置发件人分类` action), `12.dp` paper strips for blocked remote images / unsubscribe, `16.dp` elevated paper `CalendarInviteCard`, Verified Teal OTP banner, and zero-flicker harmonized `HtmlBodyWebView` (automatically adapts to `#FFFFFF` / `#242932` / `#000000` via `MaterialTheme.colorScheme`, `#puremail-body-root` `getBoundingClientRect().height` measurement eliminating height feedback loops, and spacer-table/padding normalization preventing mobile text crush, with CSP `script-src 'none'` strictly enforced).
- **Settings, Push Relay, Backup & Security**: Unified elevated paper `SectionCard`s on the tray, `16.dp` tactile inputs, `52.dp` pill CTAs, `PureMailSealBadge` on Biometric Lock & About, and bespoke provider emblems on Account Management.

---

## 7. Motion & Reduced-Motion

Navigation motion lives in `navigation/NavTransitions.kt` and is routed through the single symmetric resolver in `PureMailNavGraph.kt`. Motion follows Material 3 Expressive roles: **spatial** springs move/scale surfaces (`fastSpatialSpec()`), while **effects** springs drive fades (`fastEffectsSpec()`); each transition pairs matching spec families and never mixes default/fast effects asymmetrically.

### PureMailMotion Tokens (`ui/motion/MotionTokens.kt`)
| Token | Value | Usage |
| :--- | :--- | :--- |
| `SharedAxisXEnterOffsetFraction` | `0.16f` | Entering / popped-exit horizontal shared-axis travel |
| `SharedAxisXExitOffsetFraction` | `0.06f` | Exiting / popped-enter horizontal shared-axis travel |
| `ModalRiseOffsetFraction` | `0.10f` | Modal-rise vertical travel (enter from bottom / exit to bottom) |
| `FadeThroughScale` | `0.96f` | Fade-through and modal-content scale |
| `ModalBackgroundScale` | `0.96f` | Covered background screen scale during modal rise/pop |
| `ReducedMotionFadeDurationMs` | `120` | Symmetric fade duration when reduced motion is active |

### Navigation Transition Matrix
| Destination family | Transition | Enter / Exit | Pop enter / Pop exit |
| :--- | :--- | :--- | :--- |
| Standard hierarchical pushes (Onboarding, AddAccount, Mailbox, Thread, Attachment, Settings + sub-screens) | **Shared Axis X** | Slide from right + fade / slide out left + fade | Reverse slide from left + fade / slide out right + fade |
| Search (from any source screen) | **Fade Through** | Scale + fade in / scale + fade out | Symmetric scale + fade in/out |
| Compose, AttachmentPreview, MessageFile (from any source screen) | **Modal Rise** | Rise from bottom + scale + fade; covered background scales/fades out | Modal slides down + scales/fades out; background scales/fades back in |

### Reduced-Motion Contract
- Reduced motion is active when **either** the in-app `reduceMotion` accessibility setting is enabled **or** the system animator scale is disabled (`Settings.Global.ANIMATOR_DURATION_SCALE == 0` / `ValueAnimator.areAnimatorsEnabled() == false`), surfaced via `LocalReduceMotion`.
- In reduced motion, all spatial/scale navigation transitions are replaced by a symmetric `fadeIn` / `fadeOut` using `PureMailMotion.ReducedMotionFadeDurationMs` (`120ms`), and Material components use `PureMailMotion.ReducedMotionScheme`.
- Navigation remains **predictive-back safe**: the NavHost relies on standard Navigation Compose transitions/resolvers without custom back interception, so system predictive-back progress and cancellation stay intact.

---

## 8. Localization (EN / ZH) & Accessibility

- **100% EN == ZH Key Parity**: `app/src/main/res/values/strings.xml` and `values-zh/strings.xml` maintain identical key sets (verified programmatically before every release).
- **Touch Targets & Contrast**: Minimum `48.dp` targets (`52–56.dp` CTAs, `64.dp` rows), WCAG AA contrast on all `on*` pairs, `contentDescription` on interactive controls, and full edge-to-edge `statusBarsPadding()` / `navigationBarsPadding()` / `imePadding()`.
