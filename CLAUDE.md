# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Build & Development Commands

```bash
just run          # build + install + launch on connected device
just build        # debug APK
just release      # release APK (minified + R8)
just install-release-dev  # release-speed build installed as com.squads.app.dev
just format       # auto-format with ktlint
just ktlint       # check code style
just lint         # Android lint
just test         # unit tests
just test-device  # instrumented tests (requires device/emulator)
just maestro      # run all Maestro UI test flows
just logcat       # filtered logcat for com.squads.app.dev
just restart      # kill + relaunch
just ship 0.3.0   # bump version, tag, and push
```

Gradle directly: `./gradlew assembleDebug`, `./gradlew installDebug`, `./gradlew ktlintCheck`.

**Build variants**: Debug builds use `applicationIdSuffix = ".dev"` (`com.squads.app.dev`) so dev and production versions can coexist on the same device. Debug shows as "Squads Dev" in the launcher. The `releaseDev` build type copies `release` (minified, R8) with the same `.dev` package and dev resources, and is profileable: use it to measure performance. Auth tokens are isolated per variant (separate SharedPreferences). Maestro flows and justfile commands target the `.dev` package. When launching via adb, the activity class keeps the original package: `adb shell am start -n com.squads.app.dev/com.squads.app.MainActivity` (not `com.squads.app.dev.MainActivity`).

Maestro binary: `~/.maestro/bin/maestro` (not in PATH). Run individual flows with `~/.maestro/bin/maestro test .maestro/<flow>.yaml`.

## Architecture

MVVM with Jetpack Compose. Single-activity app (`MainActivity`) → `SquadsApp()` composable root → conditional auth gate → `MainApp` with 5 bottom-nav tabs.

**Navigation**: Navigation 3 with type-safe serializable routes (`ui/navigation/Routes.kt`). `NavigationState` manages independent back stacks per tab. `SharedViewModelStoreNavEntryDecorator` enables ViewModel sharing between parent/child entries.

**Data flow**: Domain-focused API classes (`TeamsApiClient` for chat/presence/teams ~800 LOC, `MailApi`, `CalendarApi`) → Repositories (`ChatRepository`, `MailRepository`) → Room DB → ViewModels expose `StateFlow` → Compose UI collects state. Shared JSON helpers in `JsonExtensions.kt` (`str()`, `objects()`).

**Real-time**: `TrouterClient` maintains a WebSocket to Teams' Trouter service for instant message notifications and presence updates. Falls back to polling (15-60s for chat list, 10-30s for active chat, 5min for presence). `NetworkMonitor` provides reactive connectivity state.

**Background notifications** (`data/push/`): off by default, turned on in the settings (`PushSettingsSection`). `TrouterPushService` is a foreground service that keeps the Trouter socket open without Google services. `PushBootReceiver` restarts it after a reboot or an app update. It stops when the sign-in or the guest access is lost, and never runs in demo mode. The service skips your own messages and channel threads. `ChatNotifier` skips the chat open on screen and messages it has already shown. The service can connect Trouter before the chat screen exists, so `ChatsViewModel` follows `trouterClient.isConnected` instead of a one-time event.

**Auth**: Microsoft device code OAuth flow via `AuthManager`. Uses a public client ID (no client secret). Tokens cached in-memory by scope with 60s expiry buffer, refresh token persisted in SharedPreferences.

**Demo mode**: `authManager.mockLogin()` sets a sentinel refresh token (`"mock_refresh_token"`). `TeamsApiClient` checks `isDemoMode` at the top of every public API method and routes to `MockRepository` for demo data. Check `authViewModel.isDemoMode` to branch UI behavior.

**Organizations (tenants)**: an account has a home organization and can be a guest in others. `TeamsApiClient.listTenants()` reads them from the Teams `users/tenants` endpoint (`TenantParser`), and `TenantSwitcherSheet` picks one. `AuthManager` stores the active tenant (`null` means home) and gets tokens from that tenant. `AuthViewModel.switchTenant()` first checks that the target tenant gives a token. Then it stops polls and Trouter, clears API caches and Room, and sets the new tenant. If access is lost later, the app returns to the home organization. The tenant list and your own avatar use the home tenant. Guest chats, photos and the region use the active tenant.

**Session lifecycle**: Hilt-scoped ViewModels survive logout (scoped to Activity, not Compose). Each ViewModel observes `AuthManager.onSessionStart()` (a `Flow` that emits on login after logout) to reinitialize. `ChatsViewModel` also handles logout teardown (cancel polling, stop Trouter). `AuthViewModel.logout()` orchestrates cleanup: clear Room DB + disk cache on IO, then clear API client state + memory cache, then reset auth.

**Calls** (`calling/`): an optional module, only in the build with `-PwithCalling` (flavors `standard` and `calling`). `app/src/standard` holds empty versions of the hooks in `app/src/calling` (`Calls.kt`), so the two files must keep the same functions. `CallEngine` runs one call at a time, and anything that starts, answers or ends one holds its lock. The release workflow builds both APKs. `consumer-rules.pro` keeps the classes WebRTC loads by name: after a WebRTC update, start a real call with a minified build.

## Key Conventions

- **Compose**: Material 3 Expressive (`MaterialExpressiveTheme`, expressive motion) with Inter font (Google Fonts). Haze library for the glass nav bar and headers.
- **Tab screens** use `GlassHeaderScaffold(header, scrolled)`: a fixed header whose blur fades in once the list scrolls, with the header height passed to the content as top padding. Call `ScrollToTopOnTabReselect(route, listState)` so tapping the current tab scrolls back to the top. Tab switches have no animation; detail pages (chat, mail, settings) slide in from the right.
- **Shared components** live in `ui/components/` — `Avatar`, `GroupAvatar`, `ScreenHeader`, `UnreadBadge`, `PresenceBadge`, `LoadingScreen`, etc. Use `ScreenHeader(title, actions)` for tab headers (48dp minimum content height, 64dp with padding).
- **Icons**: Tabler outline icons as `res/drawable/ic_*.xml`, with a 1.75 stroke, shown with `painterResource`. To add one, copy its paths from tabler.io/icons into the same format, and set `autoMirrored` on arrows that point sideways. The Material icons library is not used.
- **Corners**: use `MaterialTheme.shapes`: `small` for chips and images, `medium` for cards and buttons, `large` for text fields. People's avatars are circles.
- **ktlint**: default `ktlint_official` style (ktlint 1.x has no Android mode; switching to `android_studio` would reformat the code). `.editorconfig` lets `@Composable` functions start with a capital and turns off the property naming rule. Run `just format` before committing.
- **DI**: Hilt. `@HiltViewModel` on ViewModels, `AppModule` provides OkHttpClient, ImageLoader (Coil 3 with auth interceptor), Room DB, and DAOs.
- **ProGuard**: Release builds minified. Rules in `app/proguard-rules.pro` keep data models, Hilt, Room, Nav3, and Jsoup classes.
- **Optimistic UI**: Chat messages sent locally with `id="local-{clientMessageId}"` before API confirmation. The same id goes to Teams as `clientmessageid`, and the echo is matched on it (`viewmodel/OptimisticMerge.kt`). Opening a chat marks it as read locally (Room) then sends consumption horizon to the API. Send via `sendTextMessage()`/`sendHtmlMessage()` (typed API, no boolean toggle).
- **Message actions**: long-pressing a message opens `MessageActionsSheet`: Teams' six quick reactions, reply, copy, and edit or delete for your own messages. Tapping a reaction chip adds or takes back yours. Reactions go to the chat service on `teams.cloud.microsoft` (`chatsvcCloudBase()`), and only a DELETE takes one back. `ChatsViewModel.applyMessageAction` shows the change at once and, if Teams refuses it, puts back only that message. An edit keeps a reply's quote and images (`editedHtml`). Before it saves, it reads the message again and sends its files back, or stops if they are missing (`keepAttachments`). Messages with mentions, links or formatting cannot be edited. Actions reach Teams one at a time, in order.
- **Read receipts**: one-to-one chats show an eye on your newest message that the other person has read. `getReadMarkers` loads the markers when the chat opens, and Trouter's `ReadHorizonUpdate` moves them live (`ReadReceipts.kt`). Only the marker of `memberId` counts, so your own never shows as theirs.
- **Chat photos**: up to 4 per message. `ChatMediaApi` resizes each photo to 1920px at most, converts it to JPEG and uploads it to the Teams media service with read access for that chat. `ChatMessageComposer` builds the HTML. If the upload or the send fails, `ChatsViewModel` keeps the text, photos and reply as a draft for that chat.
- **Files in chats**: `ChatMessageComposer.parseNonImageFiles` turns `properties.files` into links, or into a notice when security policy blocked the file. Room stores that HTML, `sharedFiles` reads it back, and `FileChip` shows each file.
- **Presence**: Type-safe `PresenceAvailability` enum (in `Models.kt`) with `fromString()`, `displayName`, and `isOnline`. `Avatar` accepts an optional `presence: PresenceAvailability?` to overlay a `PresenceBadge`. Presence data flows through `ChatsViewModel.presenceMap: Map<String, PresenceAvailability>` fed by two sources: (1) real-time Trouter subscription via UPS pubsub, and (2) 5-minute polling fallback. The Trouter subscription is established on connect by `onTrouterConnected()` and re-established on reconnect.
- **ChatDetailScreen**: Opening a chat shows cached Room messages first, then the network result. `ChatSkeleton` fills the page until the slide-in ends and messages exist. Split into `ChatDetailScreen.kt` (~310 LOC), `ChatDetailComponents.kt` (message bubbles, input bar), and `ImageViewer.kt`. `ChatAvatar` composable (in `ui/components/`) deduplicates GroupAvatar/Avatar selection logic.
- **HTML messages**: Teams messages are HTML. `HtmlParser` extracts text, `EmojiManager` normalizes emoji rendering. Replies use `<blockquote>` formatting. Image blocks keep the HTML `width`/`height` so the bubble reserves the space (with a skeleton) before the image loads.
- **App cards**: apps post `RichText/Media_Card` messages (an Adaptive Card base64-encoded in `<Swift b64=…>`) or put cards in `properties.cards`. `CardHtml` turns adaptive, hero, thumbnail and connector cards into simple HTML that the normal renderer shows. `SHOWN_MESSAGE_TYPES` lists the message types the chat keeps.
- **Loading**: `LatestLoad` runs one load at a time per list (a newer load cancels the older one, and only the latest clears the loading flag). Lists keep their header while loading and show `ListSkeleton` under it; `KeepAtTopOnPrepend` keeps a list at the top when rows arrive above.
- **Chat history**: older pages follow the chat service's `_metadata.backwardLink`, rebuilt on our own chat service address (`ChatHistory.kt`). Infinite scrolling and in-chat search share one paging state per chat, behind a lock, in `ChatsViewModel`. Search stops at 600 messages; scrolling has no cap.
- **Search**: the Search tab matches chat titles, message text (Teams search service) and mail (Graph `$search`). Tapping a result opens it in its own tab with `Navigator.openFromSearch`, and Back returns to Search. Chats and channels share the in-page search field (`InPageSearch.kt`); matches scroll to the centre with `animateScrollToCenter`.
- **Mail**: `MailApi` loads mail folders recursively (`childFolders` with pagination and encoded folder IDs), messages, and detail (with inline CID attachment resolution). `MailScreen` has a folder switcher chip in the header opening an expandable folder tree sheet (`MailFoldersSheet`), mail list, and `MailDetailScreen` with a WebView for rich HTML rendering (dark mode aware, auth token injection for inline images). `MailViewModel` tracks `currentFolderId`; Room observes by folder via `flatMapLatest`.
- **Mail actions**: read/unread, archive and delete go through `MailRepository`. Opening a mail marks it as read once its content has loaded. Delete moves the mail to Deleted Items. In that folder, delete is permanent and asks first. Older pages follow Graph's `nextLink`, which uses `$skip`, so a move or delete reloads the first page. `MailAttachmentHelper` downloads an attachment to the cache and opens it in another app.
- **Calendar RSVP**: `CalendarViewModel.respondToEvent` sends accept, tentative or decline, and updates the event only after Graph accepts the answer.
- **Teams threads**: `ChannelMessage` has `subject` and `replies: List<ChannelMessage>` (computed `replyCount`). `TeamsScreen` shows thread subjects and expandable reply sections with `AnimatedVisibility`.

## API & Token Management

`TeamsApiClient` handles Microsoft service endpoints (Graph, ChatSvcAgg, IC3, Presence, and the Teams search service on `substrate.office.com`) with separate token scopes. Message search uses the search service because Graph `/search/query` answers 403 for this client: its Graph token has no Chat.Read. A refused search token hides message results without signing the user out, unless a Graph token shows the sign-in itself is revoked. `MailApi` and `CalendarApi` reuse TeamsApiClient's HTTP/token helpers via `internal` access. Token acquisition uses `Mutex` for thread-safety. Image loading goes through Coil with a custom `AuthHeaderInterceptor` that injects Bearer tokens for Graph photo URLs.

## Testing

- **Unit tests** (JUnit 6): `HtmlParserTest`, `JsonExtensionsTest`, `PresenceAvailabilityTest`, `TimeExtensionsTest` in `app/src/test/`. Run with `just test`.
- **UI tests** (Maestro): flows in `.maestro/` covering demo login, tab navigation, chat open, search, teams/channels, thread replies, mail, profile/logout. Run with `just maestro`.
