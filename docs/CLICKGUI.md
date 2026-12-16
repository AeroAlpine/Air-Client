# Client settings

Choose **Client settings** on the title screen or press **Right Shift** in a world.
Browse categories on the left, select a module in the middle, and change its settings
on the right. Click the switch beside a module to toggle it. Right-click a module
for quick actions. Some features require a world.

## Appearance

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

Click a number beside a slider for precise entry. Use the two ends of the CPS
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
keybindings, and HUD layout. The selected interface, artwork, Impasto UI, reduced motion,
favorites, and recent items are stored separately in
`config/air-interface.properties`. Switching profiles keeps those preferences.
Legacy retains its own light and dark wallpapers. Only Legacy renders liquid
glass, weather, album tints, and the glass damage, ripple and death effects.
Air uses solid HUD panels and optional outlines. The **Panel** and **Outline**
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
