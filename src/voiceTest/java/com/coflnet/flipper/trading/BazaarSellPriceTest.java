package com.coflnet.flipper.trading;

import java.util.List;

public final class BazaarSellPriceTest {
    public static void main(String[] args) {
        check(!Trade.coversCost(9_999.9, 50_000, 1.25), "reject the undercut in issue #55");
        check(!Trade.coversCost(50_100, 50_000, 1.25), "gross profit can still be a net loss");
        check(!Trade.coversCost(50_632.9, 50_000, 1.25), "one tick below break-even");
        check(Trade.coversCost(50_633, 50_000, 1.25), "first valid price tick");
        check(Trade.coversCost(80, 79, 1.25), "exact break-even");
        check(Trade.coversCost(0.3, 0.3, 0), "untaxed fractional break-even");
        check(Trade.coversCost(0.1, 0, 1.25), "valid price for inventory with unknown cost");
        check(!Trade.coversCost(0, 0, 0), "zero price");
        check(!Trade.coversCost(Double.POSITIVE_INFINITY, 50_000, 1.25), "invalid sale price");
        check(!Trade.coversCost(50_633, Double.NaN, 1.25), "invalid purchase price");
        check(!Trade.coversCost(50_633, 50_000, 100), "invalid tax rate");

        double preset = ScreenUtil.unitPrice(List.of("§7Unit Price: §650,633 coins", "Total: 3,240,512 coins"));
        double confirmation = ScreenUtil.unitPrice(List.of("§7Price per unit: §69,999.9 coins", "Total: 639,993.6 coins"));
        check(Trade.coversCost(preset, 50_000, 1.25), "valid preset before a price drop");
        check(confirmation == 9_999.9 && !Trade.coversCost(confirmation, 50_000, 1.25),
                "recheck the actual price from the confirmation");
        check(ScreenUtil.unitPrice(List.of("Unit price: 0.1 coins")) == 0.1, "decimal unit price");
        check(ScreenUtil.unitPrice(List.of("Total price: 3,240,512 coins")) < 0, "total is not a unit price");
        check(ScreenUtil.unitPrice(List.of("Price per unit: 50k coins")) < 0, "require an exact quoted price");
        System.out.println("PASS Bazaar sell price floor, tax, tick rounding and confirmation quotes");
    }

    private static void check(boolean condition, String reason) {
        if (!condition) {
            throw new AssertionError(reason);
        }
    }
}
