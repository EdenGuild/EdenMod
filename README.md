# EdenMod

The client-side companion mod for members of the Eden Wynncraft guild, for
Minecraft **1.21.11** on Fabric. Its core feature is a live bridge between Discord
and in-game guild chat, and it adds a set of guild, war and raid tools on top.

## Features

- **Guild chat bridge.** Guild chat is forwarded to the guild's Discord channel
  through the [EdenBot](https://github.com/EdenGuild/EdenBot) backend, and Discord
  messages show up in-game. Account linking uses Wynncraft's official OAuth2.
- **Territory and war tools.** Attack timers, territory outlines, tower bars, war
  DPS and attendance tracking, and a territory upgrade guide.
- **Raids and parties.** Party creation and listing, raid party tracking, party
  health bars, and raid helpers.
- **Guild management.** Ally management, the guild log, reward payouts, aspect
  giveaways and promotion cycles.
- **Chat extras.** Custom emotes (and a radial emote wheel), image previews for
  links, click-to-reply shouts and a congratulate button.
- **Interface.** A movable HUD, custom item textures and labels, ground-item
  visibility rules, and command aliases and keybinds.

## Install

1. Install [Fabric Loader](https://fabricmc.net/use/) and
   [Fabric API](https://modrinth.com/mod/fabric-api) for Minecraft 1.21.11.
2. Download the latest `edenmod-*.jar` from the
   [releases page](https://github.com/EdenGuild/EdenMod/releases) (or [Modrinth](https://modrinth.com/mod/edenmod)) and
   put it in your `mods` folder.
3. Optional: [Mod Menu](https://modrinth.com/mod/modmenu) adds a config button for
   EdenMod.

## Getting started

1. Press **B** (rebindable in Controls, or use the config button in Mod Menu) to
   open the Eden Bridge screen.
2. Click **Link account**. You can also change the backend URL here if needed.
3. Your browser opens the Wynncraft authorization page. Approve it, and when it says
   "Linked", return to Minecraft.
4. Join Wynncraft. While you are on a `*.wynncraft.com` server and linked, guild
   chat is bridged both ways automatically.

Your settings are saved to `config/edenmod.json` in your Minecraft directory. The mod
also keeps downloaded updates and their signature attestations in an `edenmod/` folder
there. The bridge only runs on Wynncraft servers and stops when you leave. Switching
Minecraft accounts ends the session, so one account's token can't be used by another.

## Commands

All commands start with `/eden`; run `/eden help` in-game for the full list.

| Command | What it does |
| --- | --- |
| `/eden config` | Open the config screen |
| `/eden online` | Show who is connected to the bridge |
| `/eden mail <player> <message>` | Leave a member a message for their next login |
| `/eden tc <message>` (or `/e`) | Chat with travelers and members |
| `/eden wars [days]` | Guild war counts, same as on Discord |
| `/eden wiki <query>` | Look up a Wynncraft wiki page |
| `/eden emojis` | Open the chat emote picker |
| `/eden cf`, `/eden diceroll` | Flip a coin, roll a die |
| `/eden party` | List open parties; click one to join |
| `/eden party create <raid> [note]` | Open a raid party |
| `/eden party join <id>`, `leave [id]`, `disband` | Manage your party |
| `/eden anni <size> [note]` | Open an Annihilation party (2-10 players) |
| `/eden event` | Open the event missions screen |
| `/eden event rewards` | Check your pending event LE |
| `/eden cycle` | Open the promotion cycle leaderboard |
| `/eden ally view` | View guild ally activity |
| `/eden rewards` | Show your pending aspects, emeralds and warpay |
| `/eden aspects optout`, `emeralds optout`, `warpay optout` | Opt out of (or back into) a reward type |
| `/eden command alias`, `/eden command keybind` | Open the command alias and keybind editors |
| `/eden update`, `/eden update download` | Check for an update, or download it (applied when the game exits) |

Some commands are limited by guild rank:

- Chiefs: `/eden gift <member> <aspect|emerald|tome> <amount>`,
  `/eden dump <member>`, `/eden deduct <aspects|emeralds> <member> <amount>`
  and `/eden aspects pending`.
- Strategists and above: `/eden ally add <name>` and `/eden ally remove <name>`.

## Using EdenMod on Wynncraft

EdenMod is a quality-of-life mod built to work within Wynncraft's rules, and its
features have been discussed with Wynncraft staff. It only activates on official
Wynncraft servers. In short:

- **Chat.** It reads chat you can already see. Guild chat is relayed to your guild's
  Discord channel when you have linked your account, and relayed Discord messages are
  shown locally. Some chat is restyled (emotes, clickable shouts, a congratulate
  button), and routine territory-economy announcements are hidden.
- **Menus and commands.** Some guild features send ordinary Wynncraft commands, such
  as `/party list` or `/gu manage`, and read the menus they open in the background to
  keep data in sync.
- **Updates.** The mod checks this repository's GitHub releases for new versions. It
  downloads an update when you ask it to and applies it when the game exits.

EdenMod isn't affiliated with or endorsed by Wynncraft, Mojang or Microsoft.

## Building

Requires JDK 21 on your `PATH`.

```bash
./gradlew build        # Windows: gradlew.bat build
```

The installable jar is then at `build/libs/edenmod-*.jar` (not the `-sources` one).

To work on the code, also run `pre-commit install` once. It sets up a commit hook that
formats the Java sources with Spotless.

## Contributing

Contributions are welcome. See [`CONTRIBUTING.md`](CONTRIBUTING.md).

## License

EdenMod's source code is licensed under the GNU Affero General Public License,
version 3 only (AGPL-3.0-only). See [`LICENSE.md`](LICENSE.md) for the full text.

Third-party components keep their own licenses; see
[`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md). The AGPL does not extend to the
images in `resources/assets/edenmod/textures/`. The project does not claim ownership
of those textures and emotes and does not license them; see the notices file.

As set out in sections 15 and 16 of the license, EdenMod is provided "as is", without
warranty of any kind, and its authors are not liable for damages arising from its use.
