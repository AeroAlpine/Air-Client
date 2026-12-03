package com.coflnet.flipper.trading;

import com.coflnet.flipper.data.ItemNames;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/** Worker-side operations. Validate the menu and the exact stack again on the client thread. */
final class CraftMenu {
    private static final int[] GRID = {10,11,12,19,20,21,28,29,30};
    private final Trader trader;
    CraftMenu(Trader trader) { this.trader=trader; }
    private boolean active() { return trader.craftCanClick(); }
    private boolean waitFor(BooleanSupplier condition, long timeout) {
        long end = System.currentTimeMillis()+timeout;
        do {
            if (!active()) return false;
            if (condition.getAsBoolean()) return true;
            ScreenUtil.sleep(70);
        } while (System.currentTimeMillis()<end);
        return false;
    }
    static String id(ItemStack stack) {
        if (stack.isEmpty()) return "";
        var tag=stack.get(DataComponents.CUSTOM_DATA);
        if (tag != null) {
            String id=tag.copyTag().getStringOr("id","");
            if (!id.isEmpty()) return id;
        }
        // Vanilla raw materials can arrive without ExtraAttributes.
        return ItemNames.productId(ScreenUtil.cleanName(stack.getHoverName().getString()));
    }
    static Map<String,Integer> inventory() {
        var items=ScreenUtil.sync(() -> {
            var found=new HashMap<String,Integer>();
            var player=Minecraft.getInstance().player;
            if(player==null) return null;
            for(int i=0;i<36;i++) {
                var stack=player.getInventory().getItem(i);
                if(!stack.isEmpty()) found.merge(id(stack),stack.getCount(),Integer::sum);
            }
            return found;
        });
        if(items==null) throw new IllegalStateException("Inventory unavailable");
        return items;
    }
    private static ChestMenu menu(String prefix) {
        var client=Minecraft.getInstance();
        if(client.player==null || client.gameMode==null || !(client.gui.screen() instanceof AbstractContainerScreen<?> s)
                || !ScreenUtil.cleanName(s.getTitle().getString()).startsWith(prefix)
                || !(s.getMenu() instanceof ChestMenu m)) return null;
        return m;
    }
    private boolean open(String command,String title) {
        if (!active()) return false;
        trader.craftCommand(command);
        return waitFor(()->Boolean.TRUE.equals(ScreenUtil.sync(()->menu(title)!=null)),4000);
    }
    boolean verify(CraftPlanner.Recipe recipe) {
        trader.craftCommand("viewrecipe "+recipe.output());
        return waitFor(()->Boolean.TRUE.equals(ScreenUtil.sync(()->{
            var m=menu("");
            if(m==null || m.getContainer().getContainerSize()<36 || !id(m.getSlot(25).getItem()).equals(recipe.output())) return false;
            for (int pos : new int[]{23,25,32}) {
                var lore=m.getSlot(pos).getItem().get(DataComponents.LORE);
                if (lore!=null && lore.lines().stream().map(t->ScreenUtil.cleanName(t.getString()).toLowerCase(Locale.ROOT))
                        .anyMatch(t->t.contains("recipe is locked") || t.contains("haven't unlocked this recipe")
                                || t.contains("have not unlocked this recipe"))) return false;
            }
            if(m.getSlot(25).getItem().getCount()!=recipe.count()) return false;
            for(int i=0;i<GRID.length;i++) {
                var s=m.getSlot(GRID[i]).getItem();
                String want=recipe.grid()[i];
                if(want.isEmpty()) { if(!s.isEmpty() && !s.getItem().toString().contains("glass_pane")) return false; }
                else if(!want.equals(id(s)+":"+s.getCount())) return false;
            }
            return true;
        })),4000);
    }
    private void click(ChestMenu m,int slot,int button,ContainerInput action) {
        var client=Minecraft.getInstance();
        if(!active() || client.player==null || client.player.containerMenu!=m) throw new IllegalStateException("Menu changed");
        client.gameMode.handleContainerInput(m.containerId,slot,button,action,client.player);
    }
    private static int playerSlot(ChestMenu m,String item,int max) {
        var inv=Minecraft.getInstance().player.getInventory();
        for(var slot:m.slots) if(slot.container==inv && id(slot.getItem()).equals(item) && slot.getItem().getCount()<=max)
            return slot.index;
        return -1;
    }
    boolean craft(CraftPlanner.Recipe recipe) {
        int initial = inventory().getOrDefault(recipe.output(),0);
        if (!open("craft","Craft Item")) return craftFailed(recipe, "crafting table");
        if (!waitFor(() -> Boolean.TRUE.equals(ScreenUtil.sync(() -> {
            var current = menu("Craft Item");
            if (current == null || current.getContainer().getContainerSize() <= GRID[8]) return false;
            var available = inventory();
            return recipe.ingredients(1).entrySet().stream().allMatch(
                    entry -> available.getOrDefault(entry.getKey(),0) >= entry.getValue());
        })),2500)) return craftFailed(recipe, "crafting table materials");
        var table = ScreenUtil.sync(() -> menu("Craft Item"));
        if (table == null) return craftFailed(recipe, "crafting table");
        // Hypixel sometimes drops or doubles a grid click. Fill, wait briefly for the output,
        // then repair whatever cell is off (wrong count, stray item) instead of giving up.
        for (int attempt = 0; attempt < 3; attempt++) {
            if (!clearStrayCells(table, recipe)) return craftFailed(recipe, "stray grid items (" + gridState(table) + ")");
            for (int i = 0; i < GRID.length; i++) {
                String spec = recipe.grid()[i];
                if (spec.isEmpty()) continue;
                int split = spec.lastIndexOf(':');
                String item = spec.substring(0,split);
                int needed = Integer.parseInt(spec.substring(split+1));
                if (!fillCell(table,GRID[i],item,needed)) {
                    int slotIndex = i;
                    String actual = ScreenUtil.sync(() -> "slot=" + describe(table.getSlot(GRID[slotIndex]).getItem())
                            + ", cursor=" + describe(table.getCarried()) + ", inventory=" + inventory().getOrDefault(item,0));
                    return craftFailed(recipe, "slot " + GRID[i] + " needs " + needed + "x " + item + " (" + actual + ")");
                }
            }
            if (waitFor(() -> Boolean.TRUE.equals(ScreenUtil.sync(() -> {
                if (menu("Craft Item") != table) return false;
                if (!table.getCarried().isEmpty()) {
                    stashCursor(table);
                    return false;
                }
                var out = table.getSlot(23).getItem();
                if (!id(out).equals(recipe.output()) || out.getCount()!=recipe.count()) return false;
                click(table,23,0,ContainerInput.QUICK_MOVE);
                return true;
            })), attempt == 2 ? 6000 : 2500)) {
                return waitFor(() -> inventory().getOrDefault(recipe.output(),0)>=initial+recipe.count(),3000)
                        || craftFailed(recipe, "crafted item receipt");
            }
            if (Boolean.TRUE.equals(ScreenUtil.sync(() -> menu("Craft Item") != table))) break;
            System.out.println("[Craft] " + recipe.name() + ": kein Ergebnis, Grid wird korrigiert (" + gridState(table) + ")");
        }
        return craftFailed(recipe, "recipe output (" + gridState(table) + ")");
    }

    /** Shift-clicks items out of cells the recipe leaves empty or that hold another item. */
    private boolean clearStrayCells(ChestMenu table, CraftPlanner.Recipe recipe) {
        for (int i = 0; i < GRID.length; i++) {
            int slot = GRID[i];
            String spec = recipe.grid()[i];
            String want = spec.isEmpty() ? "" : spec.substring(0, spec.lastIndexOf(':'));
            Boolean stray = ScreenUtil.sync(() -> {
                if (menu("Craft Item") != table) return null;
                var stack = table.getSlot(slot).getItem();
                if (stack.isEmpty() || id(stack).equals(want)) return false;
                click(table, slot, 0, ContainerInput.QUICK_MOVE);
                return true;
            });
            if (stray == null) return false;
            if (stray && !waitFor(() -> Boolean.TRUE.equals(ScreenUtil.sync(() -> menu("Craft Item") == table
                    && table.getSlot(slot).getItem().isEmpty())), 1500)) return false;
        }
        return true;
    }

    private String gridState(ChestMenu table) {
        return String.valueOf(ScreenUtil.sync(() -> {
            var sb = new StringBuilder();
            for (int slot : GRID) {
                var stack = table.getSlot(slot).getItem();
                sb.append(slot).append('=').append(stack.isEmpty() ? "-" : stack.getCount() + "x" + id(stack)).append(' ');
            }
            return sb.append("out=").append(describe(table.getSlot(23).getItem())).toString();
        }));
    }

    private static final int GRID_CLICK_BURST = 8;

    private boolean fillCell(ChestMenu table, int dest, String item, int needed) {
        long deadline = System.currentTimeMillis() + Math.max(12_000, needed*400L);
        int noProgress = 0;
        boolean wholeStackPlaced = false;
        while (active() && System.currentTimeMillis() < deadline) {
            trader.craftProgress();
            GridMove[] issued = new GridMove[1];
            boolean canPlaceWhole = !wholeStackPlaced;
            if (!waitFor(() -> {
                issued[0] = ScreenUtil.sync(() -> nextGridMove(table,dest,item,needed,canPlaceWhole));
                return issued[0] != null;
            },1000)) return false;
            GridMove move = issued[0];
            if (move.slot == -1) return true;
            if (move.wholeStack) {
                wholeStackPlaced = true;
                // Do not repeat a left click into this grid cell after a rejection.
                ScreenUtil.sleep(140);
            }
            if (move.gridBurst) {
                // Let Hypixel settle the burst. The next burst is sized from the
                // live counts, even when only part of the last burst arrived.
                ScreenUtil.sleep(110);
                Integer count = ScreenUtil.sync(() -> menu("Craft Item") == table
                        ? table.getSlot(dest).getItem().getCount() : -1);
                if (count == null || count < 0) return false;
                if (count > move.before) noProgress = 0;
                else {
                    if (++noProgress >= 5) break;
                    ScreenUtil.sleep(140);
                }
                continue;
            }
            // Pickup, split or return: check both ends before distributing a stack.
            if (!waitFor(() -> Boolean.TRUE.equals(ScreenUtil.sync(() -> menu("Craft Item") == table
                    && table.getCarried().getCount() == move.cursorAfter
                    && table.getSlot(move.slot).getItem().getCount() == move.slotAfter)),700)
                    && ++noProgress >= 5) break;
        }
        return false;
    }

    private record GridMove(int slot, int slotAfter, int cursorAfter, boolean gridBurst, int before, boolean wholeStack) {
        GridMove(int slot, int slotAfter, int cursorAfter) { this(slot,slotAfter,cursorAfter,false,0,false); }
    }

    static int gridBurstSize(int remaining, int carried) {
        return Math.max(0, Math.min(GRID_CLICK_BURST, Math.min(remaining, carried)));
    }

    static boolean canPlaceExactStack(boolean alreadyTried, int inSlot, int remaining, int carried) {
        // A whole cursor stack that fits goes in with one left click, not one right click per item.
        return !alreadyTried && inSlot == 0 && carried > 1 && carried <= remaining;
    }

    /** Puts what the cursor carries into a matching or empty inventory slot. */
    private GridMove stashCursor(ChestMenu table) {
        var cursor = table.getCarried();
        if (cursor.isEmpty()) return null;
        int carrying = cursor.getCount();
        var inventory = Minecraft.getInstance().player.getInventory();
        int empty = -1;
        for (var slot : table.slots) {
            if (slot.container != inventory) continue;
            var stack = slot.getItem();
            if (stack.isEmpty()) { if (empty < 0) empty = slot.index; continue; }
            if (ItemStack.isSameItemSameComponents(stack,cursor)
                    && stack.getCount() + carrying <= cursor.getMaxStackSize()) {
                int expected = stack.getCount() + carrying;
                click(table,slot.index,0,ContainerInput.PICKUP);
                return new GridMove(slot.index,expected,0);
            }
        }
        if (empty < 0) return null;
        click(table,empty,0,ContainerInput.PICKUP);
        return new GridMove(empty,carrying,0);
    }

    private GridMove nextGridMove(ChestMenu table, int dest, String item, int needed, boolean canPlaceWhole) {
        if (menu("Craft Item") != table) return null;
        var cell = table.getSlot(dest).getItem();
        var cursor = table.getCarried();
        if (!cell.isEmpty() && !id(cell).equals(item)) return null;
        // Left over from an earlier cell (or a failed attempt): back into the inventory first.
        if (!cursor.isEmpty() && !id(cursor).equals(item)) return stashCursor(table);
        int left = needed - cell.getCount();
        int carrying = cursor.getCount();
        if (left < 0) {
            // Too many in the cell (two right clicks crossed a server update): take the whole
            // cell back on the cursor and place the exact amount again.
            if (carrying != 0) return stashCursor(table);
            click(table,dest,0,ContainerInput.PICKUP);
            return new GridMove(dest,0,cell.getCount());
        }
        if (left == 0) {
            if (carrying == 0) return new GridMove(-1,0,0);
            return stashCursor(table);
        }
        if (canPlaceExactStack(!canPlaceWhole,cell.getCount(),left,carrying)) {
            click(table,dest,0,ContainerInput.PICKUP);
            return new GridMove(dest,carrying,0,false,0,true);
        }
        if (carrying > 0) {
            int before = cell.getCount();
            int batchSize = gridBurstSize(left,carrying);
            for (int clickIndex = 0; clickIndex < batchSize; clickIndex++) {
                if (table.getSlot(dest).getItem().getCount() != before+clickIndex
                        || table.getCarried().getCount() != carrying-clickIndex) break;
                click(table,dest,1,ContainerInput.PICKUP);
            }
            return new GridMove(dest,table.getSlot(dest).getItem().getCount(),
                    table.getCarried().getCount(),true,before,false);
        }
        var inventory = Minecraft.getInstance().player.getInventory();
        int source = -1, size = 0, take = 0, bestDistance = Integer.MAX_VALUE;
        boolean half = false;
        for (var slot : table.slots) {
            var stack = slot.getItem();
            if (slot.container != inventory || !id(stack).equals(item)) continue;
            if (!cell.isEmpty() && !ItemStack.isSameItemSameComponents(cell,stack)) continue;
            int count = stack.getCount();
            int halfCount = (count+1)/2;
            boolean pickHalf = count > left && halfCount >= left;
            int available = pickHalf ? halfCount : count;
            int distance = available <= left ? left-available : 64+available-left;
            if (distance >= bestDistance) continue;
            source=slot.index; size=count; take=available; half=pickHalf; bestDistance=distance;
        }
        if (source < 0) return null;
        click(table,source,half ? 1 : 0,ContainerInput.PICKUP);
        return new GridMove(source,size-take,take);
    }

    private static String describe(ItemStack stack) {
        return stack.isEmpty() ? "empty" : stack.getCount() + "x " + id(stack) + " (" + stack.getItem() + ")";
    }

    private static boolean craftFailed(CraftPlanner.Recipe recipe, String where) {
        System.out.println("[Craft] " + recipe.name() + " stopped at " + where);
        return false;
    }

    int waitForStorageDecrease(int page, int slot, String item, int previous) {
        int[] after = {-1};
        return waitFor(() -> {
            after[0] = stored(page,slot,item);
            return after[0] >= 0 && after[0] < previous;
        },1900) ? after[0] : -1;
    }

    boolean checkAuctionCapacity() {
        if(!open("ah","Auction House") && !String.valueOf(ScreenUtil.screenTitle()).contains("Auction House")) return false;
        return waitFor(com.coflnet.ahflipper.AhFlipperMod::hasCraftAuctionCount,2300);
    }
    boolean withdrawCompacted(String id,int n) {
        return withdrawFromSack(id,n,n);
    }
    boolean withdrawFromSack(String id,int n,int expected) {
        trader.craftCommand("gfs "+id+" "+n);
        return waitFor(()->inventory().getOrDefault(id,0)>=expected,3500);
    }
    boolean storage(int page) {
        String title = "Ender Chest (" + page + "/";
        // Already open (the last deposit or scan): no second command.
        if (Boolean.TRUE.equals(ScreenUtil.sync(() -> menu(title) != null)) && storageLoaded(title)) return true;
        if (open("enderchest " + page, title)) return storageLoaded(title);
        if (!open("storage", "Storage")) return false;
        if (!Boolean.TRUE.equals(ScreenUtil.sync(() -> active()
                && ScreenUtil.clickIfNameExact("Ender Chest Page " + page, 0)))) return false;
        return waitFor(() -> Boolean.TRUE.equals(ScreenUtil.sync(() -> menu(title) != null)), 4000)
                && storageLoaded(title);
    }
    /** The chest's items arrive after the window: wait for its Close button. */
    private boolean storageLoaded(String title) {
        return waitFor(() -> Boolean.TRUE.equals(ScreenUtil.sync(() -> {
            var chest = menu(title);
            return chest != null && ScreenUtil.sameName(chest.getSlot(0).getItem().getHoverName().getString(), "Close");
        })), 2500);
    }
    Map<Integer, CraftDesk.Stored> scanStorage(int page) {
        if (!storage(page)) return null;
        return ScreenUtil.sync(() -> {
            var chest = menu("Ender Chest (" + page + "/");
            if (chest == null || !ScreenUtil.sameName(chest.getSlot(0).getItem().getHoverName().getString(), "Close")
                    || !ScreenUtil.sameName(chest.getSlot(1).getItem().getHoverName().getString(), "Back")) return null;
            var items = new TreeMap<Integer, CraftDesk.Stored>();
            for (int slot = 9; slot < chest.getContainer().getContainerSize(); slot++) {
                var stack = chest.getSlot(slot).getItem();
                if (!stack.isEmpty()) items.put(slot, new CraftDesk.Stored(id(stack), stack.getCount()));
            }
            return items;
        });
    }

    int emptyStorage(int page,Set<Integer> reserved) {
        var slot=ScreenUtil.sync(()->{
            var m=menu("Ender Chest ("+page+"/");
            if(m==null) return -1;
            for(int i=9;i<m.getContainer().getContainerSize();i++)
                if(m.getSlot(i).getItem().isEmpty() && !reserved.contains(i)) return i;
            return -1;
        });
        return slot==null?-1:slot;
    }
    static final int STORAGE_UNAVAILABLE = -2;

    int stored(int page,int pos,String item) {
        var count=ScreenUtil.sync(()->{
            var m=menu("Ender Chest ("+page+"/");
            if(m==null || pos<9 || pos>=m.getContainer().getContainerSize()) return STORAGE_UNAVAILABLE;
            var s=m.getSlot(pos).getItem();
            return s.isEmpty()?0:id(s).equals(item)?s.getCount():-1;
        });
        return count==null?STORAGE_UNAVAILABLE:count;
    }
    int depositQuantity(int page,String item) {
        Integer n=ScreenUtil.sync(()->{
            var m=menu("Ender Chest ("+page+"/");
            if(m==null) return 0;
            int index=playerSlot(m,item,Integer.MAX_VALUE);
            return index<0?0:m.getSlot(index).getItem().getCount();
        });
        return n==null?0:n;
    }
    boolean moveStorage(int page,int pos,String item,boolean deposit) {
        return Boolean.TRUE.equals(ScreenUtil.sync(()->{
            var m=menu("Ender Chest ("+page+"/");
            if(m==null || !m.getCarried().isEmpty() || pos<9 || pos>=m.getContainer().getContainerSize()) return false;
            if(deposit) {
                int src=playerSlot(m,item,Integer.MAX_VALUE);
                if(src<0 || !m.getSlot(pos).getItem().isEmpty()) return false;
                click(m,src,0,ContainerInput.PICKUP); click(m,pos,0,ContainerInput.PICKUP);
            } else {
                if(!id(m.getSlot(pos).getItem()).equals(item)) return false;
                click(m,pos,0,ContainerInput.QUICK_MOVE);
            }
            return true;
        }));
    }
    boolean instant(String item, int quantity, double maxCost, BooleanSupplier affordable, Runnable beforeConfirm) {
        String name = ItemNames.displayName(item);
        if (!trader.craftSearch(name, item)) return instantFailed(item, "product page");

        if (!waitFor(() -> Boolean.TRUE.equals(ScreenUtil.sync(() ->
                active() && ScreenUtil.currentScreen() == ScreenUtil.BzScreen.PRODUCT
                        && ScreenUtil.sameName(ScreenUtil.productName(), name)
                        && ScreenUtil.clickIfNameExact("Buy Instantly", 0))), 3500)) {
            return instantFailed(item, "Buy Instantly button");
        }
        if (!waitFor(() -> Boolean.TRUE.equals(ScreenUtil.sync(() -> {
            if (!active()) return false;
            var amounts = menu("");
            if (amounts == null || !matchesInstantAmountTitle(ScreenUtil.screenTitle(), name)) return false;
            for (int slot = 0; slot < amounts.getContainer().getContainerSize(); slot++) {
                var stack = amounts.getSlot(slot).getItem();
                if (stack.getItem() instanceof net.minecraft.world.item.SignItem
                        && ScreenUtil.sameName(stack.getHoverName().getString(), "Custom Amount")) {
                    SignInput.set(Integer.toString(quantity));
                    click(amounts, slot, 0, ContainerInput.PICKUP);
                    return true;
                }
            }
            return false;
        })), 5000)) {
            return instantFailed(item, "Custom Amount sign");
        }

        String[] why = {"confirmation menu not open"};
        if (!waitFor(() -> Boolean.TRUE.equals(ScreenUtil.sync(() -> {
            if (!active()) return false;
            var confirmation = menu("Confirm Instant Buy");
            if (confirmation == null) return false;
            int slot = confirmationSlot(confirmation, item, quantity, maxCost);
            if (slot < 0) {
                why[0] = "no quote for " + quantity + "x up to " + maxCost + ": " + describeConfirmation(confirmation, item);
                return false;
            }
            if (!affordable.getAsBoolean()) {
                why[0] = "no longer profitable at the quoted price";
                return false;
            }
            beforeConfirm.run();
            click(confirmation, slot, 0, ContainerInput.PICKUP);
            return true;
        })), 6500)) {
            return instantFailed(item, why[0]);
        }
        return true;
    }

    /** Lore of the confirm menu's items, for the log when no quote matched. */
    private static String describeConfirmation(ChestMenu menu, String item) {
        var parts = new ArrayList<String>();
        for (int slot = 0; slot < menu.getContainer().getContainerSize(); slot++) {
            var stack = menu.getSlot(slot).getItem();
            var lore = stack.get(DataComponents.LORE);
            if (stack.isEmpty() || lore == null || lore.lines().isEmpty()) continue;
            parts.add(slot + ":" + id(stack) + "/" + ScreenUtil.cleanName(stack.getHoverName().getString()) + " "
                    + lore.lines().stream().map(line -> ScreenUtil.cleanName(line.getString())).toList());
        }
        return "want " + item + " " + parts;
    }

    static boolean matchesInstantAmountTitle(String title, String product) {
        if (title == null) return false;
        int arrow = title.lastIndexOf('\u279c');
        if (arrow < 0 || !ScreenUtil.sameName(title.substring(0, arrow), product)) return false;
        String suffix = title.substring(arrow + 1).strip().toLowerCase(Locale.ROOT);
        // Hypixel shortens this title to fit longer product names.
        return suffix.length() >= 3 && "instant buy".startsWith(suffix);
    }

    private static boolean instantFailed(String item, String step) {
        System.out.println("[Craft] Instant buy " + item + " stopped at " + step + " (screen: " + ScreenUtil.screenTitle() + ")");
        closeOwnMenu();
        return false;
    }

    /**
     * A failed step must not leave its menu open: the trader then waited 25 s for a "foreign
     * screen" (Confirm Instant Buy) and the whole flipper stood still.
     */
    static void closeOwnMenu() {
        ScreenUtil.BzScreen screen = ScreenUtil.currentScreen();
        if (screen != ScreenUtil.BzScreen.NONE && screen != ScreenUtil.BzScreen.SIGN) {
            ScreenUtil.closeAndWait(250);
        }
    }

    /**
     * The confirm button: the stack of this product (by SkyBlock id or by name, the confirm item
     * does not always carry the id) whose lore quotes exactly {@code quantity} for at most
     * {@code maxCost}.
     */
    private static int confirmationSlot(ChestMenu menu, String item, int quantity, double maxCost) {
        String name = ItemNames.displayName(item);
        for (int slot = 0; slot < menu.getContainer().getContainerSize(); slot++) {
            var stack = menu.getSlot(slot).getItem();
            var lore = stack.get(DataComponents.LORE);
            if (stack.isEmpty() || lore == null) continue;
            if (!id(stack).equals(item) && !ScreenUtil.sameName(stack.getHoverName().getString(), name)) continue;
            var lines = lore.lines().stream().map(line -> ScreenUtil.cleanName(line.getString())).toList();
            if (acceptsQuote(lines, quantity, maxCost)) return slot;
        }
        return -1;
    }

    static boolean acceptsQuote(List<String> lines,int qty,double maxCost) {
        boolean amount=false, price=false;
        for(var line:lines) {
            String t=line.replace(",","").trim();
            var count=AMOUNT.matcher(t);
            if(count.matches()) amount=Long.parseLong(count.group(1))==qty;
            var match=PRICE.matcher(t);
            // Hypixel rounds the total up to whole coins (1,062,504 for 1,062,503.94): allow that.
            if(match.matches()) price=coins(match.group(1),match.group(2))<=quoteLimit(maxCost);
        }
        return amount && price;
    }
    static double quoteLimit(double maxCost) {
        return maxCost + Math.max(1.0, maxCost * 0.0005);
    }
    private static double coins(String number,String suffix) {
        double value=Double.parseDouble(number.replace(",",""));
        return switch(suffix==null?"":suffix.toLowerCase(Locale.ROOT)) {
            case "k" -> value*1e3; case "m" -> value*1e6; case "b" -> value*1e9; default -> value;
        };
    }
    private static final Pattern AMOUNT=Pattern.compile("Amount:\\s*([0-9]+)x?",Pattern.CASE_INSENSITIVE);
    private static final Pattern PRICE=Pattern.compile("(?:Total )?Price:\\s*([0-9.,]+)\\s*([kmb])?\\s*coins?",Pattern.CASE_INSENSITIVE);
    boolean compact(String output,int count, String input) {
        if (!open("sax","Sack")) return false;
        // /sax inserts all sackable stacks, so leave a mixed player inventory untouched.
        var inv=inventory();
        if(inv.keySet().stream().anyMatch(k -> !k.equals(input) && trader.marketSnapshot().products.containsKey(k))) return false;
        if(!Boolean.TRUE.equals(ScreenUtil.sync(()->active() && ScreenUtil.clickIfNameContains("Insert Inventory",0)))) return false;
        if(!waitFor(()->inventory().getOrDefault(input,0)==0,3500)) return false;
        return withdrawCompacted(output,count);
    }
}
