package pingplus.voicechat.client.gui;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import pingplus.voicechat.client.gui.AirCatalog.Item;
import pingplus.voicechat.client.gui.SkyblockModules.Setting;

/** Rank names ahead of setting matches. The index is independent of live toggle values. */
final class AirSearch {
    record Match(Item item,Setting setting,int score) {}
    private record Entry(Item item,String text,Setting setting,int weight) {}
    private final List<Entry> index = new ArrayList<>();

    AirSearch(List<Item> items) {
        for (var item:items) {
            index.add(new Entry(item,normalize(item.name()),null,0));
            index.add(new Entry(item,normalize(item.category().label+" "+item.name()),null,5));
            for (var group:item.groups()) for (var s:group.settings()) {
                index.add(new Entry(item,normalize(s.name()),s,8));
                index.add(new Entry(item,normalize(item.name()+" "+group.title()+" "+s.name()),s,15));
            }
        }
    }

    List<Match> find(String query) {
        String q=normalize(query);
        var found = new ArrayList<Match>();
        Match best=null;
        for (var entry:index) {
            if (best!=null && best.item!=entry.item) { found.add(best); best=null; }
            int score=score(entry.text,q);
            if (score>=0 && (best==null || score+entry.weight<best.score))
                best=new Match(entry.item,entry.setting,score+entry.weight);
        }
        if (best!=null) found.add(best);
        found.sort(Comparator.comparingInt(Match::score));
        return found;
    }

    static String normalize(String s) {
        String lower=s.toLowerCase(Locale.ROOT);
        StringBuilder text=new StringBuilder(lower.length());
        for(int i=0;i<lower.length();) {
            int cp=lower.codePointAt(i);
            if(Character.isLetterOrDigit(cp)) text.appendCodePoint(cp);
            i+=Character.charCount(cp);
        }
        return text.toString();
    }

    static int score(String text,String q) {
        if (q.isEmpty() || text.equals(q)) return 0;
        int pos=text.indexOf(q);
        if (pos>=0) return pos==0 ? 1 : 3+Math.min(pos,10);
        int start=-1, next=0;
        for(int i=0;i<q.length();i++) {
            int at=text.indexOf(q.charAt(i),next);
            if(at<0) return -1;
            if(start<0) start=at;
            next=at+1;
        }
        int skipped=next-start-q.length();
        return skipped>q.length()*3 ? -1 : 25+skipped+start;
    }
}
