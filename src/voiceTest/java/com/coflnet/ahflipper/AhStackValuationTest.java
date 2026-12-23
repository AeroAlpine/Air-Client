package com.coflnet.ahflipper;

import java.util.List;

public final class AhStackValuationTest {
    public static void main(String[] args) {
        long now = System.currentTimeMillis();
        var single = sale("Auction item", 1, 1_000_000, now);
        var fullStack = sale("Auction item", 64, 64_000_000, now);
        var partialStack = sale("Auction item", 16, 16_000_000, now);
        var old = sale("Auction item", 1, 100, now - 8L * 24 * 60 * 60 * 1000);
        List<AhMarketData.Sold> sales = List.of(single, fullStack, partialStack, old);

        var item = new AhItem();
        item.tag = "ENCHANTED_ENDER_PEARL";
        item.count = 1;
        var unit = AhMarketData.referenceMedian(item, sales, now);
        check(unit.median == 1_000_000 && unit.average == 1_000_000 && unit.sales == 3,
                "three recent sales of different sizes give the same one-item price");
        check(unit.minPrice == 1_000_000 && unit.maxPrice == 1_000_000 && unit.coeffVariation == 0,
                "stack size cannot create price volatility");

        item.count = 8;
        var stack = AhMarketData.referenceMedian(item, sales, now);
        check(stack.median == 8_000_000 && stack.average == 8_000_000,
                "the reference is a total for the listing's actual stack");
        check(fullStack.price == 64_000_000, "keep whole-auction prices for consumers such as investments");

        var withCoins = sale("Auction item", 2, 2_000_100, now);
        withCoins.nbt.addProperty("stored_coins", 100);
        item.count = 3;
        check(AhMarketData.referenceMedian(item, List.of(withCoins), now).median == 3_000_000,
                "deduct embedded coins before converting the stack total");

        var compared = AhMarketData.averageForComparable(List.of(single, fullStack, partialStack), item, 0);
        check(compared.average == 3_000_000 && compared.sample == 3 && compared.excluded == 0,
                "comparable sales normalize before rejecting outliers");

        var runeSales = List.of(sale("Music Rune I", 1, 3_000_000, now),
                sale("Music Rune I", 16, 48_000_000, now),
                sale("Music Rune II", 1, 90_000_000, now));
        var rune = AhMarketData.runeStats(runeSales, 1, 4);
        check(rune.sales == 2 && rune.median == 12_000_000 && rune.average == 12_000_000,
                "rune levels stay separate and scale to the target stack");
        check(AhMarketData.priceForCount(10, 3, 5) == 17, "round only after scaling to the target");
        check(AhMarketData.priceForCount(100, 0, 1) == 0, "reject an invalid sample quantity");
        check(AhMarketData.priceForCount(100, 1, 0) == 0, "reject an invalid listing quantity");

        System.out.println("PASS Auction reference, rune and comparable valuations across stack sizes");
    }

    private static AhMarketData.Sold sale(String name, int count, long price, long end) {
        var sale = new AhMarketData.Sold();
        sale.itemName = name;
        sale.count = count;
        sale.price = price;
        sale.end = end;
        return sale;
    }

    private static void check(boolean condition, String reason) {
        if (!condition) {
            throw new AssertionError(reason);
        }
    }
}
