package com.coflnet.terminal;

import com.coflnet.terminal.TerminalFeed.Quote;
import com.google.gson.Gson;
import com.google.gson.JsonParseException;

import java.util.*;

/** A local paper portfolio. Targets are one-shot and only checked while the screen is open. */
final class TerminalBook {
    record Position(long units, double entry) {
        double cost() { return units * entry; }
    }
    record Alert(double target, boolean above) {
        boolean matches(double price) { return price > 0 && (above ? price >= target : price <= target); }
    }

    private static final Gson JSON = new Gson();
    final Set<String> stars = new LinkedHashSet<>();
    final Map<String, Position> holdings = new LinkedHashMap<>();
    final Map<String, Alert> alerts = new LinkedHashMap<>();
    String selected = "";

    String encode() { return JSON.toJson(this); }

    static TerminalBook decode(String json) {
        try {
            var book = JSON.fromJson(json, TerminalBook.class);
            if (book != null && book.stars != null && book.holdings != null && book.alerts != null) {
                if (book.selected == null) book.selected = "";
                book.stars.removeIf(Objects::isNull);
                book.holdings.values().removeIf(p -> p == null || p.units <= 0 || !valid(p.entry) || !Double.isFinite(p.cost()));
                book.alerts.values().removeIf(a -> a == null || !valid(a.target));
                return book;
            }
        } catch (JsonParseException ignored) {}
        return new TerminalBook();
    }

    private static boolean valid(double n) { return n > 0 && Double.isFinite(n); }

    static double amount(String input) {
        String s = input.trim().toLowerCase(Locale.ROOT);
        if (!s.matches("[0-9]+(\\.[0-9]+)?[kmb]?")) return 0;
        int power = "kmb".indexOf(s.charAt(s.length() - 1)) + 1;
        double n = Double.parseDouble(s.substring(0, s.length() - (power > 0 ? 1 : 0))) * Math.pow(1000, power);
        return valid(n) && n <= 1e15 ? n : 0;
    }

    List<Quote> check(Map<String, Quote> prices) {
        var triggered = new ArrayList<Quote>();
        alerts.entrySet().removeIf(entry -> {
            var q = prices.get(entry.getKey());
            if (q == null || !entry.getValue().matches(q.price())) return false;
            triggered.add(q);
            return true;
        });
        return triggered;
    }
}
