package com.coflnet.flipper.data;

import java.util.HashMap;
import java.util.Map;

public class MarketData {
    public long lastUpdated;
    public final Map<String, Product> products = new HashMap<>();

    public static class Product {
        public String productId;
        public record Bid(double price, long quantity) {}
        public java.util.List<Bid> bids = java.util.List.of();
        public record Ask(double price, long quantity) {}
        public java.util.List<Ask> asks = java.util.List.of();
        public double instantCost(long quantity) {
            double cost = 0;
            for (Ask level : asks) {
                long take = Math.min(quantity, level.quantity());
                cost += take * level.price();
                quantity -= take;
                if (quantity == 0) return cost * 1.04;
            }
            return Double.POSITIVE_INFINITY;
        }
        public double bestBid;
        public double bestBidVolume;
        public double bestBidOrders;
        public double bestBid2;
        public double bestAsk;
        public double bestAskVolume;
        public double bestAskOrders;
        public double sellMovingWeek;
        public double buyMovingWeek;
        public double avgSellPrice;
        public double avgBuyPrice;
        public double sellVolume;
        public double buyVolume;
        public double sellOrders;
        public double buyOrders;
    }
}
