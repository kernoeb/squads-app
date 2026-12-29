<p align="center">
  <img src=".github/assets/icon.svg" width="96" height="96" alt="Squads icon">
</p>

<h1 align="center">Squads</h1>

<p align="center">
  A fast, native Android client for Microsoft Teams and Outlook.<br>
  Chats, mail, calendar and teams in one clean app, built with Jetpack Compose and Material 3 Expressive.
</p>

<p align="center">
  <a href="https://github.com/kernoeb/squads-app/releases/latest"><img alt="Latest release" src="https://badgen.net/github/release/kernoeb/squads-app/stable?label=release&color=4F46E5"></a>
  <a href="https://github.com/kernoeb/squads-app/releases"><img alt="Downloads of the latest release" src="https://badgen.net/github/assets-dl/kernoeb/squads-app?label=latest%20downloads&color=4F46E5"></a>
  <a href="https://github.com/kernoeb/squads-app/actions/workflows/release.yml"><img alt="Build" src="https://github.com/kernoeb/squads-app/actions/workflows/release.yml/badge.svg"></a>
  <img alt="Android 8.0+" src="https://badgen.net/badge/Android/8.0%2B/3DDC84?icon=android">
  <a href="LICENSE"><img alt="License: MIT" src="https://badgen.net/github/license/kernoeb/squads-app"></a>
</p>

<p align="center">
  <a href="https://github.com/kernoeb/squads-app/releases/latest/download/app-release.apk"><img alt="Download APK" src="https://badgen.net/badge/Download/APK/4F46E5?icon=android&scale=1.5"></a>
</p>

Squads talks directly to Microsoft Graph and the Teams services. You sign in with your work or school account through Microsoft's device code flow, or try it first with demo data.

## Screenshots

<p align="center">
  <img src="screenshots/chats.png" width="24%" />
  <img src="screenshots/chat-detail.png" width="24%" />
  <img src="screenshots/mail.png" width="24%" />
  <img src="screenshots/calendar.png" width="24%" />
</p>

## Features

- **Chats** — real-time conversations via Trouter, inline images, sending up to 4 photos at once, links to shared files with a notice when one is blocked by security policy, reactions, swipe-to-reply with blockquotes, a long-press menu to react to, copy, edit or delete a message, profile photos, an eye on the last message the other person has read in a one-to-one chat, cards posted by apps, and the full history as you scroll up
- **Mail** — folder navigation, importance badges, attachment indicators, rich HTML detail view with dark mode, and older mail as you scroll; mark as read or unread, archive, delete, and open attachments in other apps; remote images stay hidden until you ask for them
- **Calendar** — today/week toggle with color-coded response status, event details, attendees, and online meeting links; accept, decline or answer tentative from the app, plus an optional sync of your meetings to the Android calendar so other calendar apps, widgets and watches can show them
- **Teams** — browse teams, channels, and threaded messages with subjects, expandable replies, reactions, and search inside a channel
- **Search** — find chats, message text across all chats, and mail in the whole mailbox; tap a result to open it, or search inside a single chat
- **Notifications** — optional background service that alerts you to new chat messages while the app is closed; off by default, turn it on in the settings
- **Organizations** — switch between your home organization and those where you are a guest
- **Calls** — in a separate APK (see [Install](#install)): join meetings from the calendar with sound, video and screen share viewing, let people in from the lobby, and make or answer one-to-one calls
- **Demo mode** — explore the app with realistic sample data, no account needed

## Requirements

- Android 8.0+ (API 26)
- A Microsoft work/school account (organization accounts only)
- [just](https://github.com/casey/just) command runner (optional, for dev commands)

## Install

Download the APK with the button above, or from the [latest release](https://github.com/kernoeb/squads-app/releases/latest), and open it on your phone. Each new version installs over the previous one and keeps your login.

For calls and meetings, take [`app-calling-arm64.apk`](https://github.com/kernoeb/squads-app/releases/latest/download/app-calling-arm64.apk) instead (12 MB, for 64-bit ARM phones). It is the same app with calls added, so you can switch between the two and stay signed in. Calls are new: meetings are tested, one-to-one and incoming calls are not yet. To receive calls while the app is closed, turn on background notifications in the settings.

## Build from source

```bash
# Clone
git clone https://github.com/kernoeb/squads-app.git
cd squads-app

# Build and install on a connected device
just run

# Or use Gradle directly
./gradlew installDebug
```

On first launch, sign in with a Microsoft work/school account via the device code flow, or tap **Continue with demo data** to explore without credentials.

Debug builds install as **Squads Dev** (`com.squads.app.dev`) alongside the release version, so you can run both without losing your login session.

Calls are left out of the default build. Add `-PwithCalling` to include them, and `-Parm64Only` to keep only the ARM64 library: `./gradlew assembleCallingDebug -PwithCalling -Parm64Only`.

To judge performance, run `just install-release-dev`. It installs a minified release build under the same **Squads Dev** name and package.

## Development

```bash
just              # list all available commands
just build        # build debug APK
just release      # build release APK
just install-release-dev  # install a release-speed build as Squads Dev
just run          # build + install + launch
just devices      # show connected devices
just lint         # run lint checks
just ktlint       # check code style
just format       # auto-format code
just test         # run unit tests
just test-device  # run instrumented tests
just maestro      # run Maestro UI tests
just maestro-one search  # run one Maestro flow
just logcat       # filtered logcat output
just kill         # stop the app on the device
just restart      # kill + relaunch
just apk-size     # build and print the APK size
just clean        # clean build artifacts
just deps         # show project dependencies
just ship 0.9.0   # bump version, tag, and push
```

## Tech stack

| Layer | Tech |
|-------|------|
| UI | Jetpack Compose, Material 3 Expressive |
| Navigation | Navigation 3 (type-safe routes, kotlinx.serialization) |
| Architecture | MVVM, StateFlow, coroutines |
| Networking | OkHttp 5 |
| Images | Coil 3 |
| Persistence | Room |
| Background work | WorkManager (calendar sync), foreground service (chat notifications) |
| DI | Hilt |
| Auth | Microsoft OAuth device code flow |
| API | Microsoft Graph, Teams Chat Service, Teams search service, Trouter |
| HTML | Jsoup |
| Effects | Haze (glass headers and nav bar) |
| Performance | Baseline profiles |
| Splash | AndroidX SplashScreen |
| Linter | ktlint via ktlint-gradle |
| UI Testing | Maestro |
| Unit Testing | JUnit 6 (Jupiter) |
| Font | Inter via Google Fonts |
| Icons | Tabler Icons |

## Project structure

```
app/src/main/java/com/squads/app/
├── auth/           # OAuth flow & token management
├── data/           # API clients (TeamsApiClient, MailApi, CalendarApi), models,
│   │                 HTML and app card parsers, chat history, photo upload, message search
│   ├── calendar/   # Sync of meetings to the Android calendar
│   ├── db/         # Room database, entities, DAOs, mappers
│   ├── push/       # Background chat notifications
│   └── repository/ # ChatRepository, MailRepository
├── di/             # Hilt dependency injection
├── ui/
│   ├── auth/       # Login screen
│   ├── calendar/   # Calendar views
│   ├── chats/      # Chat list, detail, components, image viewer
│   ├── components/ # Shared UI (Avatar, ChatAvatar, ScreenHeader, badges)
│   ├── mail/       # Mail list, folder chips & HTML detail (WebView)
│   ├── navigation/ # Navigation graph & type-safe routes
│   ├── profile/    # Settings and sign out
│   ├── search/     # Search screen
│   ├── teams/      # Teams, channels, messages
│   └── theme/      # Colors, typography
└── viewmodel/      # ViewModels for each feature

.maestro/             # Maestro UI test flows (demo login, navigation, etc.)
app/src/test/         # JUnit 6 unit tests (parsers, search, paging, calendar sync, navigation)
```

## Disclaimer

This project is not affiliated with, endorsed by, or officially connected to Microsoft. Use of Microsoft's APIs may be subject to their terms of service. Use at your own risk.

## License

[MIT](LICENSE)
