package pingplus.voicechat.client.gui.air;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.font.TextFieldHelper;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import static pingplus.voicechat.client.gui.air.AirCanvas.*;

/** A one-line editor backed by Minecraft's Unicode selection and clipboard handling. */
public final class AirField {
    private final TextFieldHelper editor;
    private final Motion caret = new Motion(0), anchor = new Motion(0);
    private String text="";
    private float offset;
    private int start;
    private long blink;
    public boolean focused;

    public AirField(int max) {
        var client=Minecraft.getInstance();
        editor=new TextFieldHelper(()->text,v->text=v,TextFieldHelper.createClipboardGetter(client),
                TextFieldHelper.createClipboardSetter(client),v->v.length()<=max && v.indexOf('\n')<0 && v.indexOf('\r')<0);
    }

    public String value() { return text; }
    public void set(String s) {
        text=s;
        editor.setCursorToEnd();
        offset=0;
        blink=System.nanoTime();
    }
    public void selectAll() { editor.selectAll(); focused=true; }
    public boolean type(CharacterEvent e) { blink=System.nanoTime(); return editor.charTyped(e); }
    public boolean key(KeyEvent e) { blink=System.nanoTime(); return editor.keyPressed(e); }

    public void point(AirCanvas c,int mouse,boolean extend) {
        focused=true;
        blink=System.nanoTime();
        int at=0, previous=0;
        while (at<text.length()) {
            int next=text.offsetByCodePoints(at,1);
            int after=c.width(text.substring(0,next),BODY,false);
            if (mouse-start+offset<(after+previous)*.5f) break;
            at=next;
            previous=after;
        }
        editor.setCursorPos(at,extend);
    }

    public void draw(AirCanvas c,int x,int cy,int w,String hint,double seconds) {
        draw(c,x,cy,w,hint,seconds,false);
    }

    public void draw(AirCanvas c,int x,int cy,int w,String hint,double seconds,boolean projected) {
        start=x;
        int pos=c.width(text.substring(0,editor.getCursorPos()),BODY,false);
        int end=c.width(text.substring(0,editor.getSelectionPos()),BODY,false);
        offset=Math.clamp(offset,Math.max(0,pos-w+3),pos);
        float px=caret.step(pos-offset,seconds,62), ax=anchor.step(end-offset,seconds,62);
        if (!projected) c.g.enableScissor(x-1,cy-10,x+w,cy+10);
        px=Math.clamp(px,0,w);
        ax=Math.clamp(ax,0,w);
        if (focused && Math.abs(px-ax)>.5) c.box(x+Math.min(px,ax),cy-7,Math.abs(px-ax),14,1,0x5971ceff);
        if (text.isEmpty()) c.line(hint,x+1,cy,w-2,BODY,false,MUTED);
        else if (projected) {
            int first=0,skip=0;
            while (first<text.length() && skip<offset) {
                first=text.offsetByCodePoints(first,1);
                skip=c.width(text.substring(0,first),BODY,false);
            }
            int last=text.length();
            while (last>first && c.width(text.substring(first,last),BODY,false)>w+offset-skip)
                last=text.offsetByCodePoints(last,-1);
            c.text(text.substring(first,last),x+skip-offset,cy,BODY,false,TEXT);
        } else c.text(text,x-offset,cy,BODY,false,TEXT);
        if (focused && (AirUi.reduced() || (System.nanoTime()-blink)%1_050_000_000L<615_000_000L))
            c.box(x+px,cy-6,1,12,.5f,ICE);
        if (!projected) c.g.disableScissor();
    }
}
