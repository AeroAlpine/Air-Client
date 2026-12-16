package pingplus.voicechat.client.gui.air;

import net.minecraft.resources.Identifier;
import pingplus.voicechat.client.gui.glass.MenuThemeSettings.Artwork;

/** Stable keys keep the selection independent of the order of the thumbnail rail. */
public enum AirArtwork {
    REFRACTION("refraction", "Glacial Refraction"),
    ATELIER("atelier", "Winter Atelier"),
    PIGMENT("pigment", "Blue Pigment"),
    IMPASTO("impasto", "Impasto"),
    VERMILION("vermilion", "Vermilion"),
    QUICKSILVER("quicksilver", "Quicksilver"),
    AFTERIMAGE("afterimage", "Afterimage"),
    AMBER("amber", "Amber");

    public final String key, label;
    public final Artwork image;

    AirArtwork(String key, String label) {
        this.key = key;
        this.label = label;
        image = new Artwork(Identifier.fromNamespaceAndPath("voicechat", "textures/gui/art/" + key + ".png"), 1672, 941);
    }

    public static AirArtwork from(String key) {
        for (var entry : values()) if (entry.key.equals(key)) return entry;
        return REFRACTION;
    }
}
