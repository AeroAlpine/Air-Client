package pingplus.voicechat.mixin.client;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.FontDescription;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import pingplus.voicechat.client.gui.glass.GlassStyle;

/** Include the actual face and raster scale in the provider's cache key, even on a live UI switch. */
@Mixin(targets="net.minecraft.client.gui.font.FontManager$CachedFontProvider")
public abstract class GlassFontMixin {
    @ModifyVariable(method="glyphs",at=@At("HEAD"),argsOnly=true)
    private FontDescription airclient$uiFont(FontDescription requested) {
        if (!FontDescription.DEFAULT.equals(requested)) return requested;
        var client=Minecraft.getInstance();
        if (client==null || client.options==null || client.options.forceUnicodeFont().get()) return requested;
        return GlassStyle.font().getFont();
    }
}
