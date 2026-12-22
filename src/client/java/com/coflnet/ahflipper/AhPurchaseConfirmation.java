package com.coflnet.ahflipper;

import com.coflnet.CoflModClient;
import com.coflnet.flipper.trading.ScreenUtil;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.Container;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.item.ItemStack;

import java.util.Objects;

/** Reads the listing under evaluation and verifies the purchase menu before sending a click. */
final class AhPurchaseConfirmation {
    private static final int AUCTION_ITEM_SLOT = 13;
    private static final int BUY_SLOT = 31;
    private static final int CONFIRM_SLOT = 11;

    record Listing(AbstractContainerScreen<?> view, ItemStack item, long price, String seller) {
        boolean matchesView(AbstractContainerScreen<?> screen) {
            long shownPrice = screen == view ? price : binPrice(screen);
            return screen.getMenu() instanceof ChestMenu chest && matches(chest.getContainer(), shownPrice);
        }

        boolean matches(Container contents, long shownPrice) {
            ItemStack shown = contents.getItem(AUCTION_ITEM_SLOT);
            if (!sameItem(item, shown)) {
                return false;
            }
            if (CoflModClient.getUuidFromStack(item) != null) {
                return true;
            }

            // Stackable items often have no UUID. Match their metadata and exact listing price,
            // and check the seller when the menu includes it.
            String shownSeller = AhScreenUtil.seller(contents);
            return price == shownPrice
                    && (seller == null || shownSeller == null || seller.equalsIgnoreCase(shownSeller));
        }
    }

    record Offer(int slot, long price) {
    }

    static final Offer LOADING = new Offer(-1, 0);
    static final Offer REJECTED = new Offer(-1, -1);

    private AhPurchaseConfirmation() {
    }

    static Listing readListing() {
        if (AhScreenUtil.currentScreen() != AhScreenUtil.AhScreen.BIN_VIEW
                || !(Minecraft.getInstance().gui.screen() instanceof AbstractContainerScreen<?> screen)
                || !(screen.getMenu() instanceof ChestMenu chest)) {
            return null;
        }
        ItemStack item = chest.getContainer().getItem(AUCTION_ITEM_SLOT);
        long price = binPrice(screen);
        return item.isEmpty() || price <= 0 ? null
                : new Listing(screen, item.copy(), price, AhScreenUtil.seller(screen));
    }

    private static long binPrice(AbstractContainerScreen<?> screen) {
        long price = AhScreenUtil.priceAt(screen, BUY_SLOT);
        return price > 0 ? price : AhScreenUtil.binPrice(screen);
    }

    static boolean sameItem(ItemStack expected, ItemStack shown) {
        if (expected.isEmpty() || shown.isEmpty() || expected.getCount() != shown.getCount()
                || !ItemStack.isSameItem(expected, shown)
                || !ScreenUtil.cleanName(expected.getHoverName().getString())
                        .equals(ScreenUtil.cleanName(shown.getHoverName().getString()))) {
            return false;
        }
        String uuid = CoflModClient.getUuidFromStack(expected);
        String shownUuid = CoflModClient.getUuidFromStack(shown);
        return uuid != null ? uuid.equals(shownUuid) : shownUuid == null
                && Objects.equals(expected.get(DataComponents.CUSTOM_DATA), shown.get(DataComponents.CUSTOM_DATA));
    }

    static Offer inspect(Container contents, String title, Listing listing, long maxPrice) {
        if (!ScreenUtil.cleanName(title).equalsIgnoreCase("Confirm Purchase")) {
            return REJECTED;
        }
        int slot = confirmSlot(contents);
        ItemStack item = contents.getItem(AUCTION_ITEM_SLOT);
        if (slot < 0 || item.isEmpty()) {
            return LOADING;
        }
        long price = AhScreenUtil.itemPrice(contents.getItem(slot));
        if (price <= 0) {
            price = AhScreenUtil.itemPrice(item);
        }
        if (price <= 0) {
            return LOADING;
        }
        if (price > maxPrice || !listing.matches(contents, price)) {
            return REJECTED;
        }
        return new Offer(slot, price);
    }

    private static int confirmSlot(Container contents) {
        if (isConfirm(contents.getItem(CONFIRM_SLOT))) {
            return CONFIRM_SLOT;
        }
        for (int slot = 0; slot < contents.getContainerSize(); slot++) {
            if (slot != AUCTION_ITEM_SLOT && isConfirm(contents.getItem(slot))) {
                return slot;
            }
        }
        return -1;
    }

    private static boolean isConfirm(ItemStack stack) {
        if (stack.isEmpty()) {
            return false;
        }
        String name = ScreenUtil.cleanName(stack.getHoverName().getString());
        return name.equalsIgnoreCase("Confirm") || name.equalsIgnoreCase("Confirm Purchase");
    }
}
