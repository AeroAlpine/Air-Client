package com.coflnet.ahflipper;

public final class AhBidOutcomeTest {
    public static void main(String[] args) {
        String uuid = "ab123456-ab12-ab12-ab12-ab1234567890";
        var attempt = new AhBidMacro.BidAttempt(uuid, "Enchanted Ender Pearl", 16, 2_900);
        check(!attempt.accepted(false, false, -1), "closing the menu is not an acknowledgement");
        check(attempt.takeConfirmation(), "the confirmation can be clicked once");
        check(!attempt.takeConfirmation(), "a second confirmation click is not sent");
        check(!attempt.accepted(false, false, -1), "a missing button after confirmation is not success");
        check(!attempt.accepted(false, true, 2_900), "a different auction cannot confirm the bid");
        check(!attempt.accepted(true, true, 2_800), "a previous highest bid cannot confirm the new bid");
        check(!attempt.accepted(true, false, 2_900), "the highest bid could belong to someone else");
        check(attempt.accepted(true, true, 2_900), "the same auction shows our new bid");

        check(!attempt.acceptReceipt("You already have the highest bid on this auction!", ""), "server rejection");
        check(!attempt.acceptReceipt("Player: Bid of 2,900 coins placed for 16x Enchanted Ender Pearl!", ""),
                "a player message is not a bid acknowledgement");
        check(!attempt.acceptReceipt("Bid of 2,800 coins placed for 16x Enchanted Ender Pearl!", ""), "wrong bid amount");
        check(!attempt.acceptReceipt("Bid of 2,900 coins placed for 64x Enchanted Ender Pearl!", ""), "wrong stack");
        check(!attempt.acceptReceipt("Bid of 2,900 coins placed for 16x Ender Pearl!", ""), "wrong item");
        check(!attempt.acceptReceipt("Bid of 2,900 coins placed for 16x Enchanted Ender Pearl!", "different"),
                "reject a different linked auction");
        check(attempt.acceptReceipt("§aBid of 2,900 coins placed for 16x Enchanted Ender Pearl!",
                uuid.replace("-", "")), "matching server receipt");
        check(attempt.accepted(false, false, -1), "a matching receipt counts even when the screen closes");

        var direct = new AhBidMacro.BidAttempt(uuid, "Squash Helmet", 1, 12_000);
        check(direct.acceptReceipt("Bid of 12,000 coins placed for Squash Helmet!", ""),
                "direct confirmation without an auction link or quantity");
        check(!direct.takeConfirmation(), "skip the button when the bid already went through");

        System.out.println("PASS Bid outcome requires matching chat or auction evidence and confirms once");
    }

    private static void check(boolean condition, String reason) {
        if (!condition) {
            throw new AssertionError(reason);
        }
    }
}
