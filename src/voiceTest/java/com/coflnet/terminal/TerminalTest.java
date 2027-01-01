package com.coflnet.terminal;

import com.coflnet.terminal.TerminalFeed.Point;
import com.coflnet.terminal.TerminalFeed.Quote;

import java.util.List;
import java.util.Map;

public final class TerminalTest {
    private static void check(boolean ok, String detail) {
        if (!ok) throw new AssertionError(detail);
    }

    public static void main(String[] args) {
        TerminalFeedTest.main(args);
        DeskAnalyticsTest.main(args);
        check(TerminalBook.amount("1.45M")==1450000, "millions");
        check(TerminalBook.amount("4k")==4000, "thousands");
        for (String invalid : List.of("0","-1","1,5","NaN","1E9999","Infinity","","1m2k"))
            check(TerminalBook.amount(invalid)==0,"Invalid number: "+invalid);
        var book=new TerminalBook();
        book.stars.add("X");
        book.holdings.put("X",new TerminalBook.Position(5,1000));
        book.alerts.put("X",new TerminalBook.Alert(2000,true));
        book.alerts.put("Y",new TerminalBook.Alert(250,false));
        book=TerminalBook.decode(book.encode());
        check(book.stars.contains("X") && book.holdings.get("X").cost()==5000,"Local book roundtrip");
        var q=new Quote("X","Item",true,2000,0,0,0,0,List.of(),List.of());
        check(book.check(Map.of("X",q)).equals(List.of(q)) && book.check(Map.of("X",q)).isEmpty(),"One shot");
        check(book.alerts.containsKey("Y") && book.alerts.get("Y").matches(200),"Missing items and falling prices");
        check(TerminalBook.decode("bad data").stars.isEmpty(),"Malformed book");
        var bars=TerminalChart.bars(List.of(new Point(1,10,5,8,11),new Point(2,12,4),new Point(5,6,3)),2);
        check(bars.size()==2 && bars.getFirst().equals(new TerminalChart.Bar(1,10,12,8,12,5)),"OHLC bucket");
        check(bars.getLast().open()==12 && bars.getLast().close()==6,"Single observation");
        System.out.println("Terminal book, targets and chart tests passed");
    }
}
