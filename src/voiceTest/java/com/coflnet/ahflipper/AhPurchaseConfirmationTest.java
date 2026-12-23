package com.coflnet.ahflipper;

import net.minecraft.SharedConstants;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemLore;

import java.util.List;

public final class AhPurchaseConfirmationTest {
    public static void main(String[] args) {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        // This headless test supplies its own components instead of loading a resource pack.
        Items.DIAMOND.builtInRegistryHolder().bindComponents(
                DataComponentMap.builder().set(DataComponents.MAX_STACK_SIZE, 64).build());
        Items.EMERALD.builtInRegistryHolder().bindComponents(DataComponentMap.EMPTY);

        ItemStack evaluated = item("Auction item", "expected-item", 1, "Seller: [VIP] Alice");
        var listing = new AhPurchaseConfirmation.Listing(null, evaluated, 1_000, "Alice");
        var contents = new SimpleContainer(27);

        contents.setItem(11, button("Confirm", "Cost: 1,000 coins"));
        check(inspect(contents, listing) == AhPurchaseConfirmation.LOADING, "wait for the item");
        contents.setItem(13, item("Auction item", "other-item", 1));
        check(inspect(contents, listing) == AhPurchaseConfirmation.REJECTED, "reject another UUID at the same price");
        contents.setItem(13, item("Different auction item", "expected-item", 1));
        check(inspect(contents, listing) == AhPurchaseConfirmation.REJECTED, "reject a different name");
        contents.setItem(13, item("Auction item", null, 1));
        check(inspect(contents, listing) == AhPurchaseConfirmation.REJECTED, "require the expected UUID");
        contents.setItem(13, item("Auction item", "expected-item", 1));
        contents.setItem(11, button("Confirm", "Cost: 1,201 coins"));
        check(inspect(contents, listing) == AhPurchaseConfirmation.REJECTED, "reject price above limit");
        contents.setItem(11, button("Confirm"));
        check(inspect(contents, listing) == AhPurchaseConfirmation.LOADING, "never click with an unreadable price");
        contents.setItem(11, button("Confirm", "Cost: 1,100 coins"));
        check(inspect(contents, listing).equals(new AhPurchaseConfirmation.Offer(11, 1_100)),
                "accept the same UUID at an allowed price");
        check(AhPurchaseConfirmation.inspect(contents, "Some Other Menu", listing, 1_200) == AhPurchaseConfirmation.REJECTED,
                "require the purchase confirmation menu");
        contents.setItem(11, button("Cancel", "Cost: 1,000 coins"));
        check(inspect(contents, listing) == AhPurchaseConfirmation.LOADING, "require a loaded Confirm button");

        var stackListing = new AhPurchaseConfirmation.Listing(null, item("Auction item", null, 16), 1_000, "Alice");
        contents.setItem(11, button("Confirm", "Cost: 1,000 coins"));
        contents.setItem(13, item("Auction item", null, 16, "Seller: Bob"));
        check(inspect(contents, stackListing) == AhPurchaseConfirmation.REJECTED, "reject a different seller");
        contents.setItem(13, item("Auction item", null, 32, "Seller: [VIP] Alice"));
        check(inspect(contents, stackListing) == AhPurchaseConfirmation.REJECTED, "reject a different quantity");
        contents.setItem(13, item("Auction item", null, 16, "Seller: [VIP] Alice"));
        contents.setItem(11, button("Confirm", "Cost: 1,100 coins"));
        check(inspect(contents, stackListing) == AhPurchaseConfirmation.REJECTED, "require exact price without a UUID");
        contents.setItem(11, button("Confirm", "Cost: 1,000 coins"));
        check(inspect(contents, stackListing).equals(new AhPurchaseConfirmation.Offer(11, 1_000)),
                "accept a matching stack and seller");
        contents.setItem(13, item("Auction item", null, 16));
        check(inspect(contents, stackListing).equals(new AhPurchaseConfirmation.Offer(11, 1_000)),
                "accept a matching stack when the menu omits the seller");

        System.out.println("PASS Auction confirmation identity, price and menu checks");
    }

    private static AhPurchaseConfirmation.Offer inspect(SimpleContainer contents,
                                                         AhPurchaseConfirmation.Listing listing) {
        return AhPurchaseConfirmation.inspect(contents, "Confirm Purchase", listing, 1_200);
    }

    private static ItemStack item(String name, String uuid, int count, String... lore) {
        var item = new ItemStack(Items.DIAMOND, count);
        setText(item, name, lore);
        var data = new CompoundTag();
        data.putString("id", "TEST_AUCTION_ITEM");
        if (uuid != null) {
            data.putString("uuid", uuid);
        }
        item.set(DataComponents.CUSTOM_DATA, CustomData.of(data));
        return item;
    }

    private static ItemStack button(String name, String... lore) {
        var button = new ItemStack(Items.EMERALD);
        setText(button, name, lore);
        return button;
    }

    private static void setText(ItemStack stack, String name, String... lore) {
        stack.set(DataComponents.CUSTOM_NAME, Component.literal(name));
        stack.set(DataComponents.LORE, new ItemLore(List.of(lore).stream()
                .<Component>map(Component::literal).toList()));
    }

    private static void check(boolean condition, String reason) {
        if (!condition) {
            throw new AssertionError(reason);
        }
    }
}
