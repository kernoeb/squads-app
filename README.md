# Squads

<p align="center">
  <a href="https://github.com/kernoeb/squads-app/releases/latest"><img alt="Latest release" src="https://img.shields.io/github/v/release/kernoeb/squads-app?label=release&color=6750A4"></a>
  <a href="https://github.com/kernoeb/squads-app/releases"><img alt="Downloads" src="https://img.shields.io/github/downloads/kernoeb/squads-app/total?color=6750A4"></a>
  <a href="https://github.com/kernoeb/squads-app/actions/workflows/release.yml"><img alt="Build" src="https://img.shields.io/github/actions/workflow/status/kernoeb/squads-app/release.yml?label=build"></a>
  <img alt="Android 8.0+" src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white">
  <a href="LICENSE"><img alt="License: MIT" src="https://img.shields.io/github/license/kernoeb/squads-app"></a>
</p>

A native Android client for Microsoft Teams & Outlook — built with Jetpack Compose and Material 3 Expressive.

Squads lets you access your chats, emails, calendar, and teams through a clean, fast, alternative interface. It authenticates via Microsoft's device code OAuth flow and talks directly to the Graph API and Teams APIs.

## Screenshots

<p align="center">
  <img src="screenshots/chats.png" width="24%" />
  <img src="screenshots/chat-detail.png" width="24%" />
  <img src="screenshots/mail.png" width="24%" />
  <img src="screenshots/calendar.png" width="24%" />
</p>

## Features

- **Chats** — real-time conversations via Trouter push notifications, inline images, reactions, swipe-to-reply with blockquotes, profile photos, cards posted by apps, and the full history as you scroll up
- **Mail** — folder navigation, importance badges, attachment indicators, read/unread state, and rich HTML detail view with dark mode
- **Calendar** — today/week toggle with color-coded response status, event details, attendees, and online meeting links, plus an optional sync of your meetings to the Android calendar so other calendar apps, widgets and watches can show them
- **Teams** — browse teams, channels, and threaded messages with subjects, expandable replies, reactions, and search inside a channel
- **Search** — find chats, message text across all chats, and mail in the whole mailbox; tap a result to open it, or search inside a single chat
- **Demo mode** — explore the app with realistic sample data, no account needed

## Requirements

- Android 8.0+ (API 26)
- A Microsoft work/school account (organization accounts only)
- [just](https://github.com/casey/just) command runner (optional, for dev commands)

## Install

<a href="https://github.com/kernoeb/squads-app/releases/latest/download/app-release.apk"><img alt="Download APK" src="https://img.shields.io/badge/Download-APK-3DDC84?style=for-the-badge&logo=android&logoColor=white"></a>

Download `app-release.apk` from the [latest release](https://github.com/kernoeb/squads-app/releases/latest) and open it on your phone. Each new version installs over the previous one and keeps your login.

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
| Background work | WorkManager (calendar sync) |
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

## Project structure

```
app/src/main/java/com/squads/app/
├── auth/           # OAuth flow & token management
├── data/           # API clients (TeamsApiClient, MailApi, CalendarApi), models,
│   │                 HTML and app card parsers, chat history, message search
│   ├── calendar/   # Sync of meetings to the Android calendar
│   ├── db/         # Room database, entities, DAOs, mappers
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
