package com.coflnet.ahflipper;

import com.google.gson.Gson;

import java.util.List;

public final class AhProtectedBiddersTest {
    private AhProtectedBiddersTest() {
    }

    public static void main(String[] args) {
        // real chat lines from the log (colour codes already stripped)
        check("helitisy".equals(AhProtectedBidders.outbidder(
                "[Auction] helitisy outbid you by 100,000 coins for Squash Helmet CLICK")), "plain");
        check("ChonkyBoi9".equals(AhProtectedBidders.outbidder(
                "[Auction] ChonkyBoi9 outbid you by 5,000 coins for  Waxed Bone Necklace CLICK")),
                "name with digits");
        check("AarZGaming".equals(AhProtectedBidders.outbidder(
                "[Auction] [MVP+] AarZGaming outbid you by 50,000 coins for Last Breath CLICK")),
                "with rank");
        check(AhProtectedBidders.outbidder("Bid of 12,000 coins placed for Squash Helmet!").isEmpty(),
                "own bid line is no outbid");

        List<String> players = List.of("helitisy", "DaftDeer4");
        check(AhProtectedBidders.isProtectedName("Helitisy", players), "case ignored");
        check(AhProtectedBidders.isProtectedName("daftdeer4", players), "second player");
        check(!AhProtectedBidders.isProtectedName("ayoxis", players), "other player");
        check(!AhProtectedBidders.isProtectedName("", players), "empty name");

        check(AhBidMacro.isPremiumBidRestriction(
                "You cannot bid on this auction because the creator is a Premium member!"),
                "premium auction chat is hidden");
        check(AhBidMacro.isPremiumBidRestriction(
                "This auction cannot be outbid, the seller is a Premium member."),
                "premium outbid chat is hidden");
        check(!AhBidMacro.isPremiumBidRestriction("You cannot bid on your own auctions!"),
                "normal bid block stays visible");
        check(!AhBidMacro.isPremiumBidRestriction("Premium member joined the lobby"),
                "unrelated premium message stays visible");

        check(AhPremiumLossFlipper.premiumListPrice(10_000_000L, 5.0) == 10_500_000L,
                "premium relist is purchase price +5%");
        check(AhPremiumLossFlipper.premiumListPrice(1L, 0.0) == 2L,
                "premium relist never equals the purchase price");

        AhFlipperConfig defaults = new AhFlipperConfig();
        check(!defaults.premiumLossFlip, "support setting defaults to off");
        check(!defaults.hasPremiumSupportConsent(), "new users must confirm support purchases");

        Gson gson = new Gson();
        check(!gson.fromJson("{}", AhFlipperConfig.class).premiumLossFlip,
                "configs without a support setting default to off");
        AhFlipperConfig legacy = gson.fromJson("{\"premiumLossFlip\":true}", AhFlipperConfig.class);
        check(!legacy.hasPremiumSupportConsent(), "old enabled settings do not grant consent");
        legacy.premiumLossFlipConfirmed = true;
        AhFlipperConfig confirmed = gson.fromJson(gson.toJson(legacy), AhFlipperConfig.class);
        check(confirmed.hasPremiumSupportConsent(), "explicit consent survives a config reload");
        confirmed.premiumLossFlip = false;
        check(!confirmed.hasPremiumSupportConsent(), "turning support off blocks purchases");

        // priority players are always protected
        List<String> priority = PriorityAccess.protectedPlayers();
        check(!priority.isEmpty(), "priority list is not empty");
        String priorityName = priority.get(0);
        check(PriorityAccess.isName(priorityName), "priority name");
        check(!PriorityAccess.isName("ayoxis"), "non-priority name");
        check(AhProtectedBidders.isProtectedName(priorityName), "priority is protected everywhere");
        check(PriorityAccess.protectedPlayers().containsAll(priority), "priority in protected list");
        System.out.println("PASS: protected bidders and premium support consent");
    }

    private static void check(boolean condition, String label) {
        if (!condition) {
            throw new AssertionError("FAIL: " + label);
        }
    }
}
