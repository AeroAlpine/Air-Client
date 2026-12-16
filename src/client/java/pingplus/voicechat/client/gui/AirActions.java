package pingplus.voicechat.client.gui;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import pingplus.voicechat.client.VoicechatClient;
import pingplus.voicechat.client.gui.air.AirUi;
import pingplus.voicechat.client.gui.AirCatalog.Item;
import pingplus.voicechat.client.gui.SkyblockModules.*;
import java.util.ArrayDeque;
import java.util.function.BooleanSupplier;

/** Only reversible edits go into history. Never replay a standalone game action. */
final class AirActions {
    private record Edit(String name,Runnable restore) {}
    private final ArrayDeque<Edit> history = new ArrayDeque<>();
    private String notice="";
    private long expires;
    private boolean error;
    private Item item;
    private final BooleanSupplier connected=()->Minecraft.getInstance().player!=null;

    void select(Item selected) { item=selected; }
    void clear() { history.clear(); }
    void tell(String message,boolean error) {
        notice=message;
        this.error=error;
        expires=System.nanoTime()+2_300_000_000L;
    }
    boolean error() { return error; }
    String notice() { return System.nanoTime()<expires ? notice : ""; }
    String undoLabel() { return history.isEmpty() ? "" : history.getFirst().name; }
    void remember(String name,Runnable restore) {
        if (history.size()>=48) history.removeLast();
        history.addFirst(new Edit(name,restore));
    }
    void undo() {
        var edit=history.poll();
        if (edit==null) return;
        edit.restore.run();
        tell("Undid "+edit.name,false);
    }

    boolean canRun(Item target) {
        if (!target.worldOnly() || connected.getAsBoolean()) return true;
        tell("Join a world to run this action.",true);
        return false;
    }

    void flip(Item target) {
        if (!target.switchable() || !canRun(target)) return;
        flip(target.name(),target.enabled(),target.toggle(),!target.worldOnly());
        AirUi.touch(target.id());
    }

    void change(Toggle t) {
        // Some SkyBlock controls start/stop jobs. Keep those live-only, like module actions.
        if (item.worldOnly() && !connected.getAsBoolean() && (t.name().equals("NPC Flipping") || t.name().equals("Auto-buy"))) {
            canRun(item);
            return;
        }
        flip(t.name(),t.get(),t.flip(),!item.worldOnly());
    }

    private void flip(String name,BooleanSupplier get,Runnable flip,boolean reversible) {
        boolean before=get.getAsBoolean();
        flip.run();
        boolean on=get.getAsBoolean();
        if (before!=on) {
            if (reversible) remember(name,()->{ if(get.getAsBoolean()!=before) flip.run(); });
            tell(name+(on ? " enabled":" disabled"),false);
        }
    }

    void bind(KeyMapping key,InputConstants.Key value) {
        if (key==VoicechatClient.openGuiKey() && value.equals(InputConstants.Type.MOUSE.getOrCreate(0))) {
            tell("Left click is reserved for selecting controls.",true); return;
        }
        String previous=key.saveString();
        remember("shortcut",()->saveKey(key,InputConstants.getKey(previous)));
        saveKey(key,value);
        tell("Shortcut saved",false);
    }

    private void saveKey(KeyMapping key,InputConstants.Key value) {
        key.setKey(value);
        KeyMapping.resetMapping();
        Minecraft.getInstance().options.save();
    }

    void choice(Choice choice,String value) {
        String original=choice.get().get();
        if (original.equals(value)) return;
        remember(choice.name(),()->choice.set().accept(original));
        choice.set().accept(value);
    }

    static double quantize(Slider slider,double value) {
        double n=slider.min()+Math.round((value-slider.min())/slider.step())*slider.step();
        return Math.clamp(n,slider.min(),slider.max());
    }

    void number(Slider slider,double value,boolean snapshot) {
        double old=slider.get().getAsDouble();
        double next=item.id().equals("scale") ? value : quantize(slider,value);
        if (snapshot) {
            double lo=pingplus.voicechat.client.PlayerSettings.followCpsMin;
            double hi=pingplus.voicechat.client.PlayerSettings.followCpsMax;
            boolean pair=item.id().equals("combat") && slider.name().endsWith("CPS");
            remember(slider.name(),()->{
                slider.set().accept(old);
                if (pair) {
                    pingplus.voicechat.client.PlayerSettings.followCpsMin=lo;
                    pingplus.voicechat.client.PlayerSettings.followCpsMax=hi;
                }
            });
        }
        if (Math.abs(old-next)>1e-8) slider.set().accept(next);
    }
}
