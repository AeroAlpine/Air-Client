<h1 align="center"><img src="docs/readme/air-client.svg" width="40" height="40" align="absmiddle" alt="" /> Air Client</h1>

<p align="center"><strong>Hypixel SkyBlock macro, Bazaar flipper and AH flipper in one free Fabric client.</strong></p>

<p align="center">
  <a href="https://github.com/AeroAlpine/Air-Client/releases">
    <img src="https://img.shields.io/github/v/release/AeroAlpine/Air-Client?style=flat-square&amp;color=38bdf8" alt="Latest Air Client release" />
  </a>
  <a href="#installation">
    <img src="https://img.shields.io/badge/Fabric-Minecraft_26.2-38bdf8?style=flat-square" alt="Fabric for Minecraft 26.2" />
  </a>
  <a href="https://github.com/AeroAlpine/Air-Client/releases">
    <img src="https://img.shields.io/github/downloads/AeroAlpine/Air-Client/total?style=flat-square&amp;color=38bdf8" alt="Downloads" />
  </a>
  <a href="LICENSE">
    <img src="https://img.shields.io/badge/License-AGPL--3.0-38bdf8?style=flat-square" alt="AGPL-3.0 license" />
  </a>
  <a href="https://discord.gg/7PtUe2CThA">
    <img src="https://img.shields.io/badge/Discord-Join_the_server-5865F2?style=flat-square&amp;logo=discord&amp;logoColor=white" alt="Join the Air Client Discord" />
  </a>
</p>

<p align="center">
  <a href="https://github.com/AeroAlpine/Air-Client/releases"><strong>Download</strong></a>
  · <a href="https://discord.gg/7PtUe2CThA"><strong>Discord</strong></a>
  · <a href="#air-terminal">Market Terminal</a>
  · <a href="#screenshots">UI demos</a>
  · <a href="#features">Features</a>
  · <a href="#installation">Installation</a>
  · <a href="#hotkeys">Hotkeys</a>
  · <a href="#faq">FAQ</a>
</p>

## Air Terminal

In [Air Client 0.5.8](https://github.com/AeroAlpine/Air-Client/releases/tag/v0.5.8) or later,
press **J** to open the SkyBlock market terminal. Search for a Bazaar item or an auction,
inspect its price history and see how many units are available at each Bazaar price.

[![Enchanted Diamond in Air Terminal with seven days of candlesticks, a depth-shaded order book and a market heatmap](docs/readme/terminal-candles.png)](docs/readme/terminal-candles.png)

| Bazaar depth | Market heatmap |
| :---: | :---: |
| [![Cumulative bid and ask quantities by price level](docs/readme/terminal-depth.png)](docs/readme/terminal-depth.png) | [![SkyBlock items colored by price change](docs/readme/terminal-heatmap.png)](docs/readme/terminal-heatmap.png) |
| **Craft Lab** | **Paper portfolio** |
| [![Recipe costs, proceeds and gross margins](docs/readme/terminal-craft.png)](docs/readme/terminal-craft.png) | [![Manual positions, unrealized profit and price alerts](docs/readme/terminal-portfolio.png)](docs/readme/terminal-portfolio.png) |

*Captured in Minecraft 26.2 with fictional quotes. Select an image for full size.*

The terminal is read-only. Star items, set price targets, or compare a moving-average
strategy with holding. Alerts run while the terminal is open. [See the controls and calculations](docs/TERMINAL.md).

## About Air Client

**Air Client** is an open-source Minecraft Fabric client for **Hypixel SkyBlock**. It brings a
**Bazaar flipper**, an **Auction House (AH) flipper**, auto-bidding, lowballing, a combat macro
with pathfinding, an Experiment Table solver and investment tools together with a full
client toolkit: ESP, Xray, KillAura, a customizable HUD and built-in voice chat.

Note: We are not affiliated in any way with *airclient* on Modrinth

## Screenshots

Air opens in **Flat UI** with frosted glass. Choose **Render → Glass & layout**
to change the tint, blur and opacity. Spatial panels are off by default.

| Flat glass in a world | Spatial workspace with blue tint |
| :---: | :---: |
| [![Flat crosshair settings with the lake visible through the glass](docs/readme/glass-flat.webp)](docs/readme/glass-flat.webp) | [![Blue glass panels with a live player preview](docs/readme/glass-blue.webp)](docs/readme/glass-blue.webp) |

### AIR // DIMENSION

[**Watch the 15-second Investment Tracker demo (MP4)**](docs/readme/spatial-investment.mp4?raw=true).
The tracker stays above the chest as the camera turns. The map follows the player
on the left. Captured in Minecraft 26.2 with fictional items, prices and charts.

[![Moving, tilting and pinning the Investment Tracker, then turning to see the map follow the camera](docs/readme/spatial-investment.webp)](docs/readme/spatial-investment.mp4?raw=true)

- **Pin a tracker** with **F10 → Spatial → Pin here → Done**. Close it to see the
  read-only table while playing. Reopen it to interact or switch back to Flat.
- **Place a HUD widget** with **G → Spatial** or middle-click it in the HUD editor.
  Widgets and trackers work independently of the main menu layout.
- **Arrange the workspace** with **Right Shift → Spatial → Arrange**.
  Drag to move, right-drag to tilt and scroll to resize. Use **Follow** and
  **Stay on** to keep a panel in view during play.

[See all spatial controls](docs/CLICKGUI.md#spatial-workspace).

<details>
<summary>Glass gallery · Tracker, HUD and workspace</summary>

Select any image for the full-size capture.

| Investment Tracker with sample data | Pinning the table |
| :---: | :---: |
| [![Five sample investments and 24-hour price charts](docs/readme/glass-tracker.webp)](docs/readme/glass-tracker.webp) | [![Tilted tracker with distance, scale and visibility controls](docs/readme/glass-pin.webp)](docs/readme/glass-pin.webp) |
| **Pinned tracker during play** | **Stats preview** |
| [![Pinned blue tracker beside a terrain map at sunset](docs/readme/glass-gameplay.webp)](docs/readme/glass-gameplay.webp) | [![Glass settings with a cash flow summary and frame rate graph](docs/readme/glass-stats.webp)](docs/readme/glass-stats.webp) |
| **HUD editor** | **Spatial widget picker** |
| [![HUD editor with resize handles and a Spatial button](docs/readme/glass-hud.webp)](docs/readme/glass-hud.webp) | [![Widget picker showing the placement of each HUD element](docs/readme/glass-picker.webp)](docs/readme/glass-picker.webp) |
| **Default glass in Spatial** | **Arranging a map** |
| [![Floating modules, settings and a 3D player preview](docs/readme/spatial-workspace.png)](docs/readme/spatial-workspace.png) | [![Map selected in Arrange with pin, size and distance controls](docs/readme/spatial-arrange.png)](docs/readme/spatial-arrange.png) |

**Follow and Pin** work together. Watch the Stats window above the chest while the map follows the camera.

[![Map following the player while Stats stays in place on the dock](docs/readme/spatial-follow-pin.webp)](docs/readme/spatial-follow-pin.webp)

</details>

<details>
<summary>Title screen and settings · Glass and Impasto</summary>

| Glass | Impasto |
| :---: | :---: |
| [![Air Client main menu with frosted glass buttons over Glacial Refraction](docs/readme/standard-menu.png)](docs/readme/standard-menu.png) | [![Impasto main menu with oil-painted buttons and a blue and white canvas](docs/readme/impasto-menu.png)](docs/readme/impasto-menu.png) |
| [![Flat settings showing default opacity, blur and dimming controls](docs/readme/standard-settings.png)](docs/readme/standard-settings.png) | [![Impasto crosshair settings with painted panels, switches and sliders](docs/readme/impasto-settings.png)](docs/readme/impasto-settings.png) |

You can use Glass, Solid or Impasto with either layout.

</details>

## Features

### SkyBlock trading and flipping

| Module | What it does |
| --- | --- |
| **Market Terminal** | Press **J** for charts, Bazaar depth, Auction House estimates, watchlists, price alerts, backtesting, crafting margins and a paper portfolio. |
| **Bazaar Flipper** | Places buy orders and sell offers, always 0.1 coins better than the best price. Limits for total investment, per session and per item, Bazaar daily limit tracking, item mode for picking your own items, and filters for coins/hour, margin, weekly volume and price swings. |
| **Bazaar Flips** | Live list of the best Bazaar flips right now, sorted by coins per hour, using the same filters as the bot. |
| **Auction Flipper (AH flipper)** | Finds underpriced BIN auctions, buys them and lists them again for profit. Minimum profit after tax, bankroll limit, lowest-BIN checks and an item blocklist (press **K** on an item). See [Support Premium Players](#support-premium-players) for the separate support purchases. |
| **Auto-Bid** | Bids on normal auctions that end soon and are worth more than the bid, and lists won items automatically. |
| **Lowballing** | Walks the hub, asks players for items and makes low offers. Smart chat replies, profit and bankroll limits, looping rounds. |
| **AH Investments** | Finds auction items that are cheap now and expected to rise over the next days. |
| **Fire Sale Skins** | Rates Fire Sale skins by expected return after the sale ends, with trend, confidence and a backtest. |
| **Item Value** | Adds the estimated market value to item tooltips, optionally broken down into enchants, stars and gems. |
| **Profit tracking** | Profit HUD for SkyBlock overall and per module, plus on-screen panels for every bot. |

### Support Premium Players

If you want to help out the maintainers, look for **Support Premium Players** in **Auction Flipper → Flipping**. This setting is off by default. Air Client asks for confirmation when you turn it on. You can turn it off at any time.

When you allow support purchases, Auto-Buy can spend your SkyBlock coins on extra BIN auctions from a list of premium sellers the project can update remotely. By default, it can accept trades with an estimated loss of up to 10% after fees. Actual proceeds depend on resale, and the purchases can happen before you've earned any profit from regular flips. The client labels these trades **Premium Support** in chat.

### SkyBlock macros and helpers

| Module | What it does |
| --- | --- |
| **Combat macro** | Walks to the chosen mobs with the pathfinder, fights them and moves on. Mob picker, one-hit mode, target queue, adjustable CPS and calm camera movement. |
| **Pathfinder** | How the bots move: jumps, parkour, safety distances, AOTV assist, stuck detection and learning from mistakes. |
| **Experiment Table solver** | Solves Chronomatron, Ultrasequencer and Superpairs with adjustable click delay. |
| **Slayer Highlight** | Outlines your slayer boss and its minibosses. |
| **Etherwarp helper** | Shows where an Etherwarp would land before you use it. |
| **Visuals** | Hide particles and mob names, mob health bars, Bazaar order colors (outbid / best price), player outlines. |
| **Sessions and breaks** | Session length and automatic breaks for the bots, server restart handling, and bots keep running while the game window is in the background. |

### Client features

- **Render:** Mob ESP, Storage ESP, Xray, Fullbright, Hitboxes, projectile preview, Zoom, shoulder cam.
- **Combat and automation:** KillAura (players and mobs), Auto Tools, Fast Place, hand swap, Force Sneak.
- **HUD:** drag-and-drop HUD editor, FPS, ping, CPS, speed, keystrokes, coordinates, arraylist, scoreboard, chat, custom crosshair, docked hotbar, Spotify widget.
- **Interface** includes a [spatial workspace](docs/CLICKGUI.md#spatial-workspace) and a flat layout. Drag, tilt and resize panels, let them follow your view or pin them in the world. Pick Glass, Solid or Impasto under **Render → Glass & layout**. Legacy UI retains its own liquid glass, weather and damage effects.
- **Voice chat:** LabyMod voice chat with push-to-talk, noise suppression and per-player volume.
- **Profiles and updates:** settings profiles and one-click updates from the main menu.

## Installation

1. Install **Fabric Loader 0.19.5+** for **Minecraft 26.2** and use **Java 25+**.
2. [Download the latest Air Client release](https://github.com/AeroAlpine/Air-Client/releases) and put the JAR together with **Fabric API** into your `mods` folder.
3. Start the Fabric profile and press **Right Shift** to open the settings.

When a newer release is out, the main menu shows an **Update** button. Download it there and restart Minecraft. See the [updater notes](docs/AUTO_UPDATER.md).

**Build from source:** with Java 25, run `./gradlew build` (`gradlew.bat build` on Windows). The JAR is written to `build/libs/`.

## Client settings

Open **Client settings** on the title screen or press **Right Shift** in a world.
Use **Ctrl+F** to search modules and individual settings, **Ctrl+K** for commands,
**Ctrl+D** to favorite a module, and **Ctrl+Z** to undo a reversible change.
On macOS, use **Command** for these shortcuts.

Switch between **Spatial** and **Flat UI** in settings. In Spatial, open **Map**,
**Stats** or **Music** in Preview and select the window icon to give it its own
position. To recover a panel, choose **Arrange → panel name → Recall**.

**Background** opens a full-screen gallery with eight artworks. You can also find
it in **Render → Appearance**. Glacial Refraction is the default. Use the sliders
beside search to adjust the tint, accent color, opacity, blur, corners, rim light,
shadows and motion. Changing the wallpaper keeps those settings. Choose **Legacy UI**
to use the original controls, or **New UI** to return. Both use the same module
settings and profiles. See the [interface guide](docs/CLICKGUI.md) for details.

## Hotkeys

| Key | Action |
| --- | --- |
| **Right Shift** | Client settings |
| **G** | HUD editor |
| **V** | Voice chat menu |
| **Caps Lock / M** | Push to talk / mute |
| **J** | Open the [Market Terminal](docs/TERMINAL.md) |
| **F7** | Bazaar Flipper on/off |
| **F9** | Auction Flipper on/off |
| **F6** | Lowballing on/off |
| **F10** / **F8** | AH Investments / Fire Sale screen |
| **K** | Block the hovered item for the AH flipper |
| **Left Alt** | Release the mouse while a bot runs |
| **Z** / **C** / **R** | KillAura / Zoom / shoulder cam |

All keys can be changed in the Minecraft controls menu. While a bot is running, **Escape** releases the mouse without opening the pause menu. Use the bot's toggle key or **All off** to stop everything.

## FAQ

**Which Minecraft version does Air Client support?**
Minecraft 26.2 with Fabric Loader 0.19.5 or newer and Java 25. future version support incoming

**Is Air Client free?**
Yes. It is open source under the AGPL-3.0 license.

**Does it have a Bazaar flipper and an AH flipper?**
Yes. Both are built in, together with Auto-Bid, lowballing, AH investments and Fire Sale skin ratings.

**Is it a hack client?**
It contains macros and client features like ESP, Xray and KillAura. Read the disclaimer below before you use them anywhere.

**Where do I get help?**
On the [Air Client Discord](https://discord.gg/7PtUe2CThA): guides for every module, release announcements and private support tickets.

## Community

Join the **[Air Client Discord](https://discord.gg/7PtUe2CThA)** for setup guides, automatic update posts, support tickets and voice channels.

## License

Licensed under the [GNU Affero General Public License v3.0 (AGPL-3.0-only)](LICENSE).
See [NOTICE](NOTICE) for copyright and [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)
for bundled components. The Air Client name and logo are not covered by the AGPL.

## Usage disclaimer

Use this client at your own risk. Follow the rules and terms of every server you connect to.

Do not use automation or cheating features on the Hypixel network or on any server that prohibits them. Use the SkyBlock automation features only on private testing instances or independent servers that are unaffiliated with Hypixel and whose operators explicitly permit automation and the specific features you enable.

Air Client is not affiliated with or endorsed by Hypixel. This notice does not override server rules, applicable terms, or third-party rights.
