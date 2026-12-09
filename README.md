# EdenMod

EdenMod is an open-source, client-side utility and quality-of-life mod for **Wynncraft**, developed for the **Eden Guild and its community**, built for Minecraft using Fabric.

Originally built to bridge in-game guild chat with Discord, EdenMod has grown into a collection of raid helpers, war and territory utilities, guild management tools, social features and visual enhancements.

**You do not need to be an Eden guild member to use EdenMod!** Many quality-of-life features are available to everyone, while members of the Eden community and the guild itself have access to additional integrated features.

EdenMod is available on [Modrinth](https://modrinth.com/mod/edenmod) and through [GitHub Releases](https://github.com/EdenGuild/EdenMod/releases).

## Features

### 💬 Chat & Communication

- **Discord Bridge** – Seamless, real-time, bidirectional communication between in-game guild chat and the Eden Discord server.
- **Traveler Chat** – Chat with guild members and community members using `/eden tc <message>` or `/e <message>`.
- **Login and Logout Notifications** – See when your fellow guild members join or leave Wynncraft.
- **Interactive Chat** – Click on shouts to reply directly, and congratulate guild members on their level-ups with a single click.
- **Image Previews** – Preview linked images directly in Minecraft.
- **Wiki Lookup** – Quickly look up information from the Wynncraft Wiki using `/eden wiki <query>`.
- **Offline Mail** – Leave messages for guild or community members using `/eden mail <player> <message>`, delivered the next time they log in.
- **Custom Emotes** – Use custom Discord emotes in-game through an emote picker (`/eden emojis`) or a radial emote wheel.

### ⚔️ Parties & Raids

- **Raid Party Finder** – Create, browse and join raid parties directly in-game, with integrated Discord role notifications.
- **Annihilation Notifications & Parties** – Receive notifications when Annihilation is active and organize parties using `/eden anni <size>`.
- **Party Health Bars & Outlines** – Keep track of your party members' health and locate them more easily during combat.
- **Ready-Up Reminders** – Receive a notification when you need to ready up.
- **Gambit Protection** – Prevent accidentally readying up with too few gambits.

#### Raid-specific helpers

- **The Canyon Colossus (TCC)** – Labyrinth minimap and exit discovery notifications.
- **Orphion's Nexus of Light (NOL)** – Athanatic Witness (Room 2 Mini) cooldown timer and Light Tower helper with visual guidance.
- **The Nameless Anomaly (TNA)** – Watched beam helper.
- **Blood Pool Tracker** – Track your raid party's Blood Pool.

### 🗺️ Wars & Territories

- **Interactive Territory Map** – Explore Wynncraft's territories directly in-game, using data from the official Wynncraft API.
- **Territory Management** – An improved territory management interface with configurable presets and upgrade assistance.
- **Attack Timer HUD** – View queued territory attacks at a glance, with a visual beacon marking the next upcoming war.
- **War Overlay** – Monitor tower DPS and effective health (EHP) during guild wars.
- **War Statistics** – Track war participation and weekly war counts.
- **War Notifications** – Receive audible alerts 25 seconds before a war begins, when one of your territories is under attack, or when your guild loses a territory.
- **Territory Borders** – Display territory boundaries directly in the world.
- **Radiance Tracking** – Track Radiance and establish one-to-one Radiance partnerships using `/eden radiance add <player>`.
- **Economy Message Filter** – Reduce chat clutter by hiding routine territory economy messages.

### 🛡️ Guild Management & Rewards

- **Reward Overview** – View pending aspects, emeralds and war payments using `/eden rewards`.
- **Reward Preferences** – Individually opt out of reward categories and opt back in whenever you wish.
- **Ally Activity** – Monitor the activity of allied guilds using `/eden ally view`.
- **Promotion Cycles** – View the current promotion cycle leaderboard using `/eden cycle`.
- **Guild Log** – Keep track of guild activity.
- **Event Missions** – Browse event missions and check pending event rewards.
- **Leadership Tools** – Additional rank-restricted utilities for reward distribution, aspect giveaways, payouts and alliance management.

### 🎲 Minigames & Community

Take a break from grinding with a collection of integrated social minigames:

- Coin flips (`/eden cf`)
- Dice rolls (`/eden diceroll`)
- Trivia
- Rare, guild-inspired outcomes, including the elusive EBK rolls!

Earn community points by winning trivia games and maintaining daily login streaks. Points can be spent on sending in-game mail.

### ✨ Visual Enhancements & Quality of Life

- **Custom Item Textures & Labels** – Easily distinguish crafted potions, food and scrolls through custom icons and concise labels indicating their effects, such as HP, MR, DMG, ELE, WD and SDR.
- **Dropped Item Scaling** – Customize the displayed size of dropped items according to your own rules.
- **Command Aliases** – Create shorter aliases for frequently used commands.
- **Custom Command Keybinds** – Assign in-game commands to configurable keybinds.
- **Customizable HUD** – Reposition overlays to suit your preferred interface layout.
- **Gammabright** – Toggle increased brightness with a configurable keybind.
- **Baby Players** – Some features are better left unexplained.
- **Easter Eggs** – You'll have to discover these yourself :3

## 👥 Feature Availability

EdenMod integrates with the Eden community's services to provide account-linked and guild-specific functionality.

| Access level | Available features |
| --- | --- |
| **Everyone** | General local quality-of-life features, visual enhancements and interface customization. |
| **Travelers & Veterans** | Additional community features, including traveler chat, raid parties, raid helpers, war features, mail and minigames. |
| **Eden Guild Members** | The full EdenMod experience, including the guild chat bridge, guild rewards and guild-specific utilities. |
| **Guild Leadership** | Additional management features based on your guild rank. |

To access community features, join the [Eden Discord server](https://discord.gg/P4bss3w) and obtain the appropriate community role.

## 📦 Installation

EdenMod runs on **Fabric** and requires [Fabric API](https://modrinth.com/mod/fabric-api).

Supported Minecraft versions are listed on [Modrinth](https://modrinth.com/mod/edenmod/versions). The Minecraft version targeted by the current development branch can be found in [`gradle.properties`](gradle.properties).

1. Install [Fabric Loader](https://fabricmc.net/use/) and Fabric API for your supported Minecraft version.
2. Download EdenMod from [Modrinth](https://modrinth.com/mod/edenmod) or download the latest compatible `edenmod-*.jar` from [GitHub Releases](https://github.com/EdenGuild/EdenMod/releases).
3. Place the downloaded JAR in your Minecraft `mods` directory.
4. Optionally install [Mod Menu](https://modrinth.com/mod/modmenu) for convenient access to the configuration screen.

### Getting Started

To access account-linked features:

1. Press **B** in-game to open the Eden Bridge screen. This keybind can be changed in Minecraft's Controls settings.
2. Select **Link account**.
3. Authorize your account through Wynncraft's official authorization page.
4. Once authorization is complete, return to Minecraft and join Wynncraft.

General local quality-of-life features do not require a linked account.

Use `/eden help` to explore all available commands and `/eden config` to customize your experience.

### Built-in Updater

EdenMod includes a built-in updater that retrieves releases from this repository:

- `/eden update` – Check for a newer version.
- `/eden update download` – Download the available update, which will be applied when Minecraft exits.

Updates are downloaded only when explicitly requested.

Join our [Discord server](https://discord.gg/P4bss3w) for announcements, changelogs, support and feature suggestions.

## ⚙️ Technical Overview

EdenMod is a client-side Fabric mod written in Java, using Fabric Loom and official Mojang mappings. It integrates with the Eden community's backend services and the official Wynncraft API.

### Backend Integration & Authentication

Account-linked functionality is provided through EdenBot, the private backend responsible for communication between EdenMod and the Eden Discord server, as well as community and guild-specific services.

Account authorization is performed using Wynncraft's official OAuth2 authorization flow. Access to community, guild and leadership features is determined by the backend based on the authenticated user's permissions.

### Session Behavior

- EdenMod only activates on official Wynncraft servers.
- The Discord bridge operates while the player is connected to Wynncraft and has an active linked session.
- Leaving Wynncraft stops the bridge.
- Switching Minecraft accounts terminates the current session to prevent an authorization token from being reused by another account.

### Local Files

EdenMod stores its configuration and update-related files within the Minecraft instance directory.

| Path | Purpose |
| --- | --- |
| `config/edenmod.json` | Persistent mod configuration. |
| `edenmod/` | Downloaded updates, signature attestations and update verification data. |

## 🛠️ Development

### Prerequisites

- JDK 21
- Git
- [pre-commit](https://pre-commit.com/) (recommended for contributors)

The repository includes the Gradle Wrapper, so a separate Gradle installation is not required.

Dependency and toolchain versions are maintained in [`gradle.properties`](gradle.properties).

### Cloning the Repository

```sh
git clone https://github.com/EdenGuild/EdenMod.git
cd EdenMod
```

### Building

```sh
./gradlew build
```

On Windows, use `gradlew.bat` instead of `./gradlew` throughout this documentation.

The resulting artifacts can be found in `build/libs/`. Use the regular `edenmod-*.jar` to install the mod, rather than the sources JAR.

### Running a Development Client

Launch a Minecraft development client with EdenMod loaded using Fabric Loom:

```sh
./gradlew runClient
```

Testing account-linked functionality requires an authenticated Minecraft account, access to a compatible backend and the appropriate community or guild permissions. The default development client is suitable for local development but may not be authenticated for multiplayer access.

### Project Structure

| Path | Purpose |
| --- | --- |
| `src/` | Main Java source code. |
| `resources/` | Mod metadata, configuration resources, textures and other assets. |
| `test/` | JUnit tests. Data files a test reads sit beside it, in a folder named after the test class. |
| `gametest/` | Client integration tests, performance tests and UI tests. |
| `.github/workflows/` | Continuous integration and release automation. |
| `build.gradle` | Build configuration, dependencies and Gradle tasks. |
| `gradle.properties` | Project, dependency and toolchain versions. |

### Code Formatting

EdenMod uses Spotless with a shared Eclipse formatter configuration to maintain consistent Java formatting.

Install the repository's pre-commit hooks before contributing:

```sh
pre-commit install
```

To apply formatting manually:

```sh
./gradlew spotlessApply
```

To check formatting:

```sh
./gradlew spotlessCheck
```

Formatting is also applied automatically during Java compilation.

## 🧪 Testing & Continuous Integration

EdenMod includes automated tests covering functionality, interface behavior and rendering performance.

### Unit Tests

Unit tests are written using JUnit and can be run independently:

```sh
./gradlew test
```

They are also executed as part of the standard build process.

Where possible, new functionality should be covered by unit tests rather than tests requiring a full Minecraft client.

### Client Gametests

Client gametests launch a real Minecraft client with EdenMod loaded, allowing functionality that cannot be adequately tested through ordinary unit tests to be verified.

The test suites cover:

- **Performance** – Detects rendering performance regressions and excessive memory allocations using Java Flight Recorder (JFR) and predefined performance budgets.
- **Behavior** – Verifies functionality involving actual Minecraft entities and game state.
- **User Interface** – Checks that the mod's screens open correctly, fit within the game window and respect GUI scaling.

Run the complete client test suite:

```sh
./gradlew runClientGameTest
```

Individual test suites can also be run when working on specific functionality:

```sh
./gradlew runClientGameTest -Pgametest.suites=ui
```

Available suites are `perf`, `behaviour` and `ui`.

Client gametests require a graphical environment and working OpenGL libraries. On headless Linux systems, they can be run using Xvfb.

Test results, logs and screenshots are saved to `build/gametest/`.

For additional information about the test infrastructure, performance budgets, headless execution and platform-specific setup, see [`gametest/README.md`](gametest/README.md).

### Continuous Integration

GitHub Actions automates the project's build, verification and release processes.

- Pull requests undergo formatting checks, unit tests and build verification.
- Client gametests run after changes land on the main development branch.
- Releases require successful build verification and client gametests.

See [GitHub Actions](https://github.com/EdenGuild/EdenMod/actions) for workflow results.

## 🤝 Contributing

Contributions are welcome, whether they involve bug fixes, new features, performance improvements, or general code quality improvements.

Please read [CONTRIBUTING.md](CONTRIBUTING.md) before submitting a contribution.

When contributing:

- Follow the existing project structure and coding conventions.
- Install and use the repository's pre-commit hooks.
- Keep changes focused and avoid unrelated modifications.
- Ensure the project builds successfully and passes the relevant tests.
- Test affected functionality in-game where appropriate.
- Consider Wynncraft's rules when introducing or modifying gameplay-related features.
- Provide a clear description of your changes and their intended behavior.

For substantial changes or new features, consider opening an issue to discuss the proposed implementation before starting development.

### Contribution Licensing

By submitting a contribution, including a pull request, patch or commit, you agree to license it under the **GNU Affero General Public License, version 3 only (AGPL-3.0-only)**, and confirm that you have the right to submit it.

You retain copyright ownership of your contributions.

If your contribution includes third-party code, images or other materials, identify their origin and applicable license so they can be reviewed and appropriately credited.

### Bug Reports & Feature Requests

Use [GitHub Issues](https://github.com/EdenGuild/EdenMod/issues) to report bugs or suggest improvements.

When reporting a bug, include relevant information such as:

- EdenMod version
- Minecraft and Fabric Loader versions
- Other installed mods, where relevant
- Steps to reproduce the issue
- Expected and actual behavior
- Relevant logs, screenshots or crash reports

Ensure that submitted logs do not contain authentication tokens, credentials or other sensitive information.

You can also reach the development team through the [Eden Discord server](https://discord.gg/P4bss3w).

## ℹ️ Wynncraft Compatibility

EdenMod is designed specifically for Wynncraft and only activates on official Wynncraft servers.

The mod is built with Wynncraft's rules in mind, and its features have been discussed with Wynncraft staff. Its functionality is intended to provide quality-of-life improvements using information and interactions available to the player.

EdenMod is an independent community project and is not affiliated with or endorsed by Wynncraft, Mojang or Microsoft.

## 📜 License

### Source Code

EdenMod's source code is licensed under the **GNU Affero General Public License, version 3 only (AGPL-3.0-only)**.

You are free to use, study, modify and redistribute the source code, subject to the terms and conditions of the license. These include the applicable requirements concerning corresponding source code, preservation of license notices and licensing of modified versions.

See [LICENSE.md](LICENSE.md) for the full license text.

### Third-party Components & Assets

Third-party components remain subject to their respective licenses. See [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) for details.

The AGPL does not extend to the images located in `resources/assets/edenmod/textures/`. The project does not claim ownership of or grant licenses for these textures and emotes.

All rights to third-party assets remain with their respective rights holders. Their inclusion in this repository does not imply that they are available under the project's source code license.

### Disclaimer of Warranty & Limitation of Liability

As specified in Sections 15 and 16 of the GNU Affero General Public License, EdenMod is provided "as is", without warranty of any kind, to the extent permitted by applicable law.

The authors and contributors disclaim liability for damages arising from the use of the software to the extent permitted by applicable law and subject to the terms of the license.
