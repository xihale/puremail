# PureMail Design System — Editorial Stationery (Material 3 Expressive)

PureMail's visual language combines **Editorial Stationery (极简信纸美学)** with **Material 3 Expressive** geometry and **Material You** dynamic color. Every screen is designed to feel like crisp, private, tactile stationery: generous negative space, quiet typographic hierarchy, purposeful hairline rules, and zero visual clutter.

---

## 1. Philosophy & Anti-Patterns

### Core Principles
1. **Airy, tactile canvas**: Let `surface` breathe. Use `24.dp` editorial horizontal margins on focused flows (Onboarding, Add Account) and `16.dp` content margins on dense lists (Inbox, Settings).
2. **One surface hierarchy, never stacked boxes**: Separate sections with spacing, subtle tonal shifts (`surface` → `surfaceContainerLow` → `surfaceContainerHigh`), or a single `1.dp` hairline rule—never nested cards inside cards.
3. **Calm, jargon-free guidance**: Keep main forms minimal and familiar (e.g. generic `密码` / `Password` field). Move setup tutorials and external deep links into an on-demand `ModalBottomSheet` triggered by a quiet `?` icon.
4. **100% Material You harmony**: Every surface, border, button, and provider emblem derives from `MaterialTheme.colorScheme` so Light, Dark, and wallpaper-derived dynamic palettes remain cohesive.

### Explicit Anti-Patterns (Do Not Introduce)
- **No double-boxed cards**: Never wrap a `Card`/`Surface` around another `Card`/`Surface` of the same visual weight.
- **No generic settings-list login**: Do not render provider selection as a flat vertical list of identical rows when an Asymmetric Bento Grid establishes clear visual hierarchy.
- **No hardcoded rainbow brand colors**: Never hardcode `#EA4335`, `#0078D4`, `#12B7F5`, etc. for provider icons or tiles.
- **No raw text monograms**: Never use plain text letters (`"G"`, `"Q"`, `"163"`, `"M"`, `"iC"`) as provider badges. Always use bespoke monochrome vector drawables (`ic_provider_*.xml`).
- **No walls of helper text on primary forms**: Keep primary inputs uncluttered; defer instructions and provider URLs to `ProviderHelpBottomSheet`.

---

## 2. Color System (Material You Dynamic `ColorScheme`)

All UI tokens are sourced from `MaterialTheme.colorScheme` (`app/src/main/java/top/xihale/puremail/theme/Theme.kt` & `Color.kt`):

| Role | Token | Usage |
| :--- | :--- | :--- |
| **Primary Canvas** | `surface` | Screen background (`Scaffold`), circular icon wells inside featured Bento tiles |
| **Segmented Card Surface** | `surfaceContainerLowest` | `SectionCard` items in Settings & Account Details |
| **Editorial Deck & Form Fill** | `surfaceContainerLow` | Onboarding bottom stationery deck, compact Bento tiles, tactile `OutlinedTextField` fill |
| **Secondary Strip & Icon Well** | `surfaceContainerHigh` | Custom IMAP/SMTP full-width strip, compact Bento icon squircle wells |
| **Featured Accent (Primary)** | `primaryContainer` / `onPrimaryContainer` | Featured Google Bento tile, Step 2 provider emblem badge, primary seal accents |
| **Featured Accent (Secondary)** | `secondaryContainer` / `onSecondaryContainer` | Featured QQ Mail Bento tile, `SectionItem` icon circles, tonal CTAs |
| **Editorial Hairline** | `outlineVariant.copy(alpha = 0.35f)` | Horizontal dividers, compact Bento tile `1.dp` border, `LinearProgressIndicator` track |
| **Input Unfocused Border** | `outlineVariant.copy(alpha = 0.45f)` | Subtle tactile border on unfocused `OutlinedTextField`s and collapsible `高级设置` |
| **Error Surface** | `errorContainer` / `onErrorContainer` | Inline `18.dp` error banners (only mounted when `resolvedError != null`) |

---

## 3. Typography & Editorial Markers

Defined in `theme/Type.kt` with editorial overrides for focused flows:

| Role | Style & Modifiers | Usage |
| :--- | :--- | :--- |
| **Editorial Display** | `headlineLarge` / `displaySmall`, `FontWeight.SemiBold`, `letterSpacing = (-0.5).sp` | Onboarding 2-line headline (`纯粹、私密的\n原生邮箱`), Step 1 `选择邮箱` |
| **Provider Title** | `headlineMedium`, `FontWeight.SemiBold`, `letterSpacing = (-0.5).sp` | Step 2 provider header paired with emblem & quiet `更换` action |
| **Editorial Micro-Label** | `labelSmall`, `letterSpacing = 2.sp`, `fontFeatureSettings = "tnum"`, `FontWeight.Medium` | Top-left `PUREMAIL` mark, tabular step counters (`01 / 02`, `02 / 02`) |
| **Tile & Strip Title** | `titleMedium` (`SemiBold` featured / `Medium` strip) & `titleSmall` (`Medium` compact) | Bento provider labels, `SectionHeader` (`primary` tint) |
| **Body & Help Steps** | `bodyMedium` / `bodySmall` on `onSurface` / `onSurfaceVariant` | Help `ModalBottomSheet` steps, inline error messages, inbox snippets |

---

## 4. Shape Ladder & Spacing Grid

Aligned with `app/src/main/java/top/xihale/puremail/theme/Shape.kt`:

### Corner Radius Ladder
| Radius | Token / Shape | Usage |
| :--- | :--- | :--- |
| `32.dp` (top only) | `RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp)` | Flush bottom stationery deck on `OnboardingScreen` |
| `28.dp` | `OpenMailboxShapes.extraLarge` | Featured Bento tiles (`124.dp` height) |
| `22.dp` | `RoundedCornerShape(22.dp)` | Compact Bento tiles (`76.dp` height) & Custom IMAP/SMTP strip (`64.dp` height) |
| `20.dp` / `4.dp` | `segmentedItemShape(index, count)` | M3 Expressive `SectionCard` groups (`20.dp` outer corners, `4.dp` inner corners, `2.dp` vertical gap) |
| `18.dp` | `RoundedCornerShape(18.dp)` | Tactile `OutlinedTextField`s, collapsible `高级设置` header, inline error banners |
| `14.dp` | `RoundedCornerShape(14.dp)` | Tonal squircle badges for compact Bento icons (`40.dp`) and Step 2 header emblem (`44.dp`) |
| `CircleShape` (`50%`) | `CircleShape` | Pill CTAs (`56.dp` primary / `52.dp` tonal), featured tile icon wells (`44.dp`), `AccountAvatar` |

### Spacing Grid (`OpenMailboxSpacing`)
- `xs = 4.dp`, `sm = 8.dp`, `md = 12.dp`, `lg = 16.dp`, `xl = 24.dp`, `xxl = 32.dp`, `segmentedGap = 2.dp`.
- **Editorial flows** (Onboarding, Add Account): `24.dp` horizontal margins, `12.dp` Bento grid gutters, `14.dp–16.dp` vertical rhythm.
- **Content flows** (Inbox, Reader, Settings): `16.dp` horizontal margins, `2.dp` segmented item gap, `64.dp` minimum row height.

---

## 5. Iconography System

1. **Brand Mark**:
   - `PureMailLogo` (`ui/components/PureMailLogo.kt`): 2-color minimalist geometric envelope dynamically colored with `MaterialTheme.colorScheme`.
   - `PureMailSealBadge` (`OnboardingScreen.kt`): Editorial stationery seal framing `PureMailLogo` with spring entrance animation.
2. **Provider Emblems (`app/src/main/res/drawable/ic_provider_*.xml`)**:
   - All 7 provider marks are bespoke `24dp × 24dp` (`viewportWidth="24"`, `viewportHeight="24"`) monochrome Android Vector Drawables tinted dynamically via `Icon(painter = painterResource(...), tint = ...)`:
     - `ic_provider_google.xml` — Geometric Google **G** mark
     - `ic_provider_qq.xml` — Minimalist **QQ penguin** silhouette
     - `ic_provider_163.xml` — NetEase **163 Mail** geometric envelope/ribbon emblem
     - `ic_provider_microsoft.xml` — Balanced **4-pane Microsoft window**
     - `ic_provider_fastmail.xml` — Folded **Fastmail** envelope wing silhouette
     - `ic_provider_icloud.xml` — Smooth geometric **iCloud** cloud silhouette
     - `ic_provider_custom_imap.xml` — Twin-blade **IMAP/SMTP server** emblem
   - **Badge Sizing**:
     - Featured Bento tiles: `44.dp` `CircleShape` (`surface`) holding `24.dp` icon tinted `contentColor`.
     - Compact Bento tiles & Custom strip: `40.dp` `RoundedCornerShape(14.dp)` (`surfaceContainerHigh` / `surface`) holding `20.dp` icon tinted `onSurface`.
     - Step 2 credentials header: `44.dp` `RoundedCornerShape(14.dp)` (`primaryContainer`) holding `22.dp` icon tinted `onPrimaryContainer`.
3. **System Icons**:
   - Exclusively use `Icons.Rounded.*` and `Icons.AutoMirrored.Rounded.*` (e.g. `ArrowBack`, `ArrowForward`, `HelpOutline`, `OpenInNew`, `NorthEast`).

---

## 6. Motion & Spring Specs

- **Seal Entrance (`OnboardingScreen`)**: Spring scale + fade (`Spring.DampingRatioMediumBouncy`, `Spring.StiffnessLow`).
- **Step Progress Hairline (`AddAccountScreen`)**: `animateFloatAsState` (`tween(280)`) on a `2.dp` `StrokeCap.Round` `LinearProgressIndicator`.
- **2-Step Transition (`AddAccountScreen`)**: `AnimatedContent` directional horizontal slide (`tween(260)` in from `±it/3` + `fadeIn(220)`) paired with `slideOutHorizontally(220)` + `fadeOut(180)`.
- **Progressive Disclosure**: `AnimatedVisibility` for inline error banners and collapsible `高级设置` server fields.
- **Loading States**: `ExpressiveLoadingIndicator` (`ui/components/ExpressiveLoadingIndicator.kt`) inside buttons and async views.

---

## 7. Component Catalog

| Surface / Component | Location | Key Specs |
| :--- | :--- | :--- |
| **Onboarding** | `feature/onboarding/OnboardingScreen.kt` | Upper `surface` canvas (`PUREMAIL`, `PureMailSealBadge`, 2-line headline, hairline) + flush `32.dp` top-radius `surfaceContainerLow` deck (`56.dp` pill `添加邮箱` + `52.dp` tonal `从备份恢复`) |
| **Add Account (2-Step)** | `feature/accounts/AddAccountScreen.kt` | Chrome-free header (`Back`, `01 / 02`, `2.dp` hairline) → Step 1 Asymmetric Bento Grid (2× `124.dp` featured + 2×2 `76.dp` compact + `64.dp` custom strip) → Step 2 Calm Form (emblem + title + `更换`, `18.dp` `surfaceContainerLow` inputs, generic `密码`, collapsible `高级设置`, `56.dp` pill `连接`, quiet `改用 OAuth`) |
| **Provider Help Sheet** | `ProviderHelpBottomSheet` in `AddAccountScreen.kt` | Triggered on `?` tap; concise numbered steps + `FilledTonalButton` (`OpenInNew`) launching verified provider URLs via `LocalUriHandler` (Google App Passwords, iCloud, Fastmail Tokens, QQ Mail) |
| **Segmented Lists** | `ui/components/SectionCard.kt` | `SectionHeader` + `SectionCard` (`20.dp` outer / `4.dp` inner, `2.dp` gap) + `SectionItem` (`64.dp` min height, `40.dp` icon circle) |
| **Inbox & Reader** | `feature/inbox/`, `feature/reader/` | Edge-to-edge scaffold, `AccountAvatar`, `CategoryButtonGroup`, one-tap OTP verification code extraction, sanitized dark-mode-aware HTML `WebView` |

---

## 8. Localization (EN / ZH) & Accessibility

- **100% EN == ZH Key Parity**: Every string in `app/src/main/res/values/strings.xml` MUST have a matching entry in `app/src/main/res/values-zh/strings.xml` (verified programmatically before release).
- **Touch Targets**: All interactive controls meet or exceed `48.dp` (`56.dp` primary pills, `52.dp` tonal pills, `64.dp` strips & `SectionItem` rows, `76.dp` / `124.dp` Bento tiles).
- **Semantics & Contrast**: Interactive `IconButton`s carry localized `contentDescription`; decorative provider emblems and directional arrows pass `contentDescription = null`. Always pair container colors with their matching `on*` token for WCAG AA contrast.
- **Edge-to-Edge Insets**: All full-screen scaffolds respect `statusBarsPadding()`, `navigationBarsPadding()`, and `imePadding()` so keyboards and gesture bars never obscure CTAs.
