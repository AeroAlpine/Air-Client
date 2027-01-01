# Air Terminal

Press **J** in a world or open **Client settings → Trading → Market Terminal → Open**.
You can also use **Open Market Terminal** in the command palette or **Terminal** in
the Investment Tracker and Bazaar Flips screens. The shortcut is rebindable.

## Find an item

- Choose **Bazaar**, **Auctions** or **Watchlist**. Type a name or product ID to filter
  that list. Use **Ctrl+F** to select the search text. Use **Cmd** on macOS.
- Select a row or use the up and down arrows. Click a column heading to sort, or
  the sort icon for volume. Select an item in the ticker to jump to its chart.
- Star the selected item with **Ctrl+D**, the star beside its name or a right-click
  on a row. **Ctrl+1** through **Ctrl+4** switch between the four tabs.
- **Esc** leaves an active field, clears a filter, then returns to the previous screen.

## Markets

The large price is the lowest visible Bazaar ask, falling back to the highest bid
when there are no asks. Auction prices are SkyCofl estimates for an item tag.
Individual listings may differ in stack size, upgrades and other attributes.

Bazaar changes compare the current quote with the first observation in this client
session. Auction changes use SkyCofl's recent reference. Until Bazaar prices move,
**Gap %** shows the ask minus the bid as a percentage of the bid. The order book
shows size and cumulative units at the nearest price levels. Its balance bar uses
the displayed rows. **Depth** includes all returned levels and spaces them by rank.
Hover to read a price and cumulative quantity. Bazaar volume combines both weekly
moving volumes. Auction volume is shown as reported by SkyCofl.

**Line** and **Candles** cover up to seven days ending at the latest observation.
Hover to inspect prices and local times. Historical averages are separate from
the current quote. Candles use the first and last observed prices in each bin
and include reported highs and lows. A single observation opens at the prior
price when available. The volume bars show the highest reported volume per bin,
which may be a rolling value. Sparse samples can leave gaps.

**Backtest** starts with 100 units of paper capital. It invests when the mean of
the previous five observations exceeds the previous twenty, and otherwise holds
cash. The simulation acts at the next observation, allows fractional units and
sells at the end. The holding comparison starts after the same 20-sample warmup.
Choose the fee per side to model costs. Both paths use observed prices with no
slippage or fill guarantees. At least 22 observations are needed.

## Heatmap, Craft Lab and Portfolio

- **Heatmap** ranks the filtered results by volume, absolute movement or price.
  Click the Bazaar map heading to switch between price changes and book imbalance.
  Imbalance is bid units minus ask units divided by their sum across all returned
  levels. Green means more bids and red means more asks. Select a tile to inspect it.
- **Craft Lab** compares buying ingredients at visible Bazaar asks with selling
  the output into Bazaar bids or at an estimated auction price. It includes
  recipes with prices for every input and output. **EST** marks auction estimates
  and quantities exceeding the visible book, priced at the last available level.
  **Full depth only** hides those recipes. The batch multiplier scales one batch
  linearly. Profit is before fees. Check the displayed unlock requirement yourself.
- **Portfolio** tracks manually entered quantities and unit costs. Saving replaces
  that item's position. Market value uses the displayed quote and excludes unpriced
  positions from both value and cost totals. It does not import Minecraft inventory.
- **Price alert** stores one upper or lower target per item. Enter amounts such as
  `2500`, `2.5k` or `1.4m`. Reaching a target removes it and shows a notice in the
  terminal and, when in a world, local chat. Targets are checked only while open.

## Data and storage

While open, the terminal checks Bazaar quotes about every 30 seconds and the auction
cache every minute. The refresh button respects request limits and the existing
auction cache. The footer shows quote ages. On failure, the last available values
can remain visible. The selected ID is sent to SkyCofl to request price history.
If unavailable, the chart can use locally observed Bazaar quotes or recent auction
sales normalized per unit. The chart labels the source.

Watchlist, targets, paper positions and last selection are local to this installation
in `config/air-interface.properties` and shared across profiles. The terminal does
not place orders, move items or enable trading modules.

## Verification

Run `./gradlew terminalTest` for offline calculations and feed tests.
Run `./gradlew -I tools/terminal-test.gradle runClientGameTest` for the isolated
Minecraft interface test with fictional data. Add `-PterminalLive` to also test the
public feeds. Captures appear in `build/run/clientGameTest/screenshots`.
