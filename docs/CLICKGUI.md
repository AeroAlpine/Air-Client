# Client settings

Choose **Client settings** on the title screen or press **Right Shift** in a world.
Air opens in **Flat UI** with glass enabled by default. Choose **Spatial** to
open the workspace as separate panels. Air remembers this choice for the title
screen and in a world. Each HUD widget and dialog has its own independent setting.
Click a module's switch to toggle it, or right-click its name for quick actions.
Some features require a world.

## Spatial workspace

The left panel has categories and a scrollable module list. The center holds search
and settings. On the right, **Preview** has four tabs.

- **Player** shows your model. Drag it to turn it in a world.
- **Map** shows a live relief of the surface around you using loaded chunks.
  Drag to rotate it and use − / + to change the area sampled. The marker tracks
  your position even when the map window is pinned.
- **Stats** shows net cash flow including open investments. Move the pointer across
  the graph to inspect up to 16 seconds of frame rate samples.
- **Music** uses the existing [Spotify integration](SPOTIFY.md) on Windows.

On Map, Stats or Music, click the window icon at the top right to pull the tab
into its own panel. Click its outlined tab to arrange it again. The × on that
panel removes its pin and brings the tab back into Preview.

Select **Arrange** in the bottom bar. Each panel has its own placement.

| Control | Action |
| --- | --- |
| Drag | Move a panel |
| Right-drag | Tilt horizontally and vertically |
| Scroll or − / + | Resize from 25% to 200% |
| Near / Far | Change distance |
| Pin here | Keep the panel at this location, facing the same direction. If a wall is closer, the center mounts just in front of it. |
| Follow | Bring the selected panel back to your view and keep its visibility setting |
| Stay on / Menu only | Show the panel during play or only while settings are open |
| Recall | Reset the selected panel, including position and pin |
| Done or Esc | Return to the controls |

For example, select **Stats**, choose **Arrange → Preview**, move the panel beside
a chest and choose **Pin here**. Pins start with **Stay on**. For a moving display,
keep the panel in **Follow** mode and turn on **Stay on**. Close settings to walk
around. Reopen with **Right Shift** to interact. The desktop never takes gameplay
clicks while closed. F1 hides it with the HUD.

If a panel is out of sight, choose **Arrange**, select its name on the fixed bar
and click **Recall**. During play a solid block in front of a pin's center hides
the entire panel. Pins are local to the save or server address and Minecraft
dimension. Servers that reuse coordinates across different islands in the same
dimension share placements. Follow positions are shared. Switching to Flat UI
hides the main workspace during play. Standalone widgets and trackers keep
their placements. Legacy displays the ordinary HUD and hides spatial panels.

## Pin one widget or tracker

You can keep the main menu flat and pin a single window.

1. Open **Investment Tracker** with **F10**, **Fire Sale** with **F8**, or
   **Bazaar Flips** from the tracker. Choose **Spatial** at the bottom.
2. Move, resize and tilt the table. Use **Pin here** to leave it in the world
   or **Follow** to move with the camera. **Stay on** keeps the table visible
   during play. **Menu only** shows it only when the window is open.
3. Choose **Done** and close the window. Reopen the tracker to interact or
   choose **Arrange → Flat** to remove its spatial placement. Other Air dialogs,
   including Profiles and voice settings, support placement while open.

For the compact Investment widget or any other editable HUD element, press
**G → Spatial** and choose its name. You can also middle-click a widget in the
HUD editor. A green dot means the widget is active. Placing an unavailable
widget saves its position without enabling the feature or changing server
requirements. Choose **Flat** to return to the original HUD position.

## Appearance

Click the sliders icon by search or open **Render → Glass & layout**. **Material**
changes the finish independently of panel placement. Glass includes separate panel,
button and HUD opacity, backdrop blur, dimming, corner radius, rim light and shadow.
The defaults are 15% panel opacity, 20% button opacity, 31% HUD opacity,
frost blur 8 and 46% shadow. Use the color fields or RGB sliders for tint
and accent. Select a numeric value
to type an exact amount. **Restore style** leaves your layout in place.

Set **Frost blur** to zero to skip the backdrop copy and blur passes.
HUD widgets use translucent tint without blur. **Motion & distance** controls
animation speed, pointer parallax and how far away pins remain visible.

Click **Background** on the title screen, use the picture icon in settings, or
open **Render → Appearance → Background**. Select a thumbnail or use the arrow
keys. Changes are saved immediately. **Done** and **Esc** both return to the
previous screen. The default artwork is **Glacial Refraction**.

Turn on **Impasto UI** in **Render → Appearance** or the background gallery to
give the menus, settings, dialogs and HUD an oil-painted finish. You can also
find the switch with **Ctrl+K**. It starts off. Artwork and control style are
independent, so you can keep the standard controls on the Impasto wallpaper
or use painted controls with any artwork.

**Reduce motion** in Appearance skips transitions and stops wallpaper movement.
The waveform icon in the header provides the same control.

## Navigation and editing

| Shortcut or control | Action |
| --- | --- |
| Ctrl+F | Search module names and settings across categories |
| Ctrl+K | Open the command palette |
| Ctrl+D | Add or remove the selected favorite |
| Ctrl+Z | Undo a reversible edit in the current screen |
| Up and down | Select a module or menu entry |
| Tab and Shift+Tab | Move between visible controls |
| Enter | Activate a focused control or submit a value |
| Esc | Dismiss a dialog, clear search, or return to the previous screen |
| Filter icon | Limit results to enabled modules |

On macOS, use **Command** for the workspace shortcuts above. Click a number
beside a slider for precise entry. Use the two ends of the CPS
range to change its lower and upper values. To change a shortcut, select its
key button and press the desired key or mouse button. While recording a
shortcut, **Esc** clears the binding and **Backspace** cancels the recording.

**Profiles** saves and loads sets of client settings. **All off** asks for
confirmation and clears the undo history. Undo never replays a game action.
In the **HUD editor**, drag to move a widget, drag a corner or scroll to
resize, and right-click to reset. **Ctrl+Z** undoes a layout change.

## Switching interfaces

**Legacy UI** on the title screen or in settings opens the original interface.
Use **New UI** in either place to return. Both share profiles, module state,
keybindings, and HUD layout. The selected interface, appearance, spatial layout,
favorites and recent items are stored separately in
`config/air-interface.properties`. Switching profiles keeps those preferences.
Legacy retains its own light and dark wallpapers. Only Legacy renders liquid
glass, weather, album tints, and the glass damage, ripple and death effects.
Air HUD panels follow the selected material. The **Panel** and **Outline**
switches share their visibility settings with the corresponding Legacy widgets.

## Implementation and checks

`AirScreen` uses the bindings in `AirCatalog` and `SkyblockModules`. Shared
drawing, typography, and input code lives in `client/gui/air`. Regenerate the
icon atlas and title wordmark with `java tools/AirIcons.java` at the project root.
Use the JVM option `-Dair.simpleShapes=true` to draw plain controls when
troubleshooting a graphics driver.

Run `./gradlew --offline runClientGameTest -PairUiTest` to exercise the new
interface in the Fabric test client. Captures go to
`build/run/clientGameTest/screenshots`. The logged timing covers CPU extraction
of the workspace draw commands. It excludes GPU execution and display time.

## Legacy controls

Press **Right Shift** to open the control center. Toggle features directly in
their category panels, and click the small gear beside a feature for additional
settings. Options appear in a separate glass window rather than expanding the
category. Groups such as **Bars**, **Player scale**, and **Glass style** have their
own gear.

The **All off** button in the top bar switches off every toggle across all
categories and gear windows, including glass drops. It applies each feature's
normal shutdown and saved preferences. Slider values, colors, layouts, and
keybinds remain available for later use. Repeated clicks keep everything off.

Drag the window's title bar to move it. Scroll inside longer option lists; toggle
buttons, sliders, and numeric fields apply changes immediately. Window positions
are kept while the current control center is open and clamped when resized.

Close the window with **×**, **Escape**, or a click outside it. That outside click
does not toggle a feature behind the window. **Tab / Shift-Tab** stay inside the
open window and scroll focused controls into view. Once the window is closed,
Escape closes the control center.

In **RENDER → Glass style**, enable **Custom glass color** and adjust **Red**,
**Green**, **Blue**, and **Glass tint**. The color applies to glass panels,
HUD backgrounds, buttons, switches, and bars, including menus. It takes priority
over Spotify's album tint while enabled; disabling it restores music-reactive
glass. Color and intensity are saved with the global glass effect preferences.

The implementation is in `src/client/java/pingplus/voicechat/client/gui/ClickGuiScreen.java`.
The focused graphical check is
`./gradlew -I tools/clickgui-options-test.gradle runClientGameTest --offline`.
It checks all gear windows, live controls, saved global tint and its rendered color,
invalid numeric input, focus, dragging,
closing, and scrolling after a resize, and saves screenshots in
`build/run/clientGameTest/screenshots`.

HUD edge toggles, the Arraylist, CPS, Speed, and Keystrokes start off. Existing saved preferences are respected.

For HUD widgets and their separate layout editor, see [WIDGETS.md](WIDGETS.md).
For the fixed-center reticle and its live preview, see [CROSSHAIR.md](CROSSHAIR.md).
For sneaking while inventories and other screens are open, see [FORCE_SNEAK.md](FORCE_SNEAK.md).

The Skyblock options also include **Etherwarp helper**, **Self glow**, and the animated
**AGG** sticker. AGG uses the shared HUD editor (normally **G**) for dragging,
resizing, and resetting its layout; visibility is saved separately.

**SKYBLOCK → Auction Flipper / Bazaar Flipper** starts or stops the corresponding
flipper. Both retain their Hypixel SkyBlock requirement. **All off** stops both.
Under **KEYS**, click **Auction Flipper** or **Bazaar Flipper**, then press a key
or mouse button to bind it. **Escape** cancels binding; changes save immediately
and also appear in Minecraft's Controls menu. **Reset keys** restores **F9** for
the Auction Flipper and **F8** for the Bazaar Flipper.
