package pingplus.voicechat.client.gui.air;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;

/** Tiled stroke drawings, see tools/AirIcons.java. */
public enum AirIcon {
    WING, SEARCH, CLOSE, GRID, STAR, RECENT, DISPLAY, EYE,
    PLAYER, BOLT, CUBE, TREND, PICK, KEYS, LAYOUT, LAYERS,
    MIC, POWER, ARROW, NEXT, DOWN, CHECK, UNDO, TARGET,
    SLIDERS, WORLD, PLUS, WINDOW, FOLDER, GEM, INFO, TRASH,
    PULSE, PANEL, PEOPLE, ACCESS, DOWNLOAD, PLAY, SORT, FILTER,
    PINNED, MINUS, DROP, BOOK, SUMMIT, UPLOAD, MEDIA, SHIELD;

    public static final Identifier ATLAS = Identifier.fromNamespaceAndPath("voicechat","textures/gui/air_icons.png");
    private static final Identifier BRAND = Identifier.fromNamespaceAndPath("voicechat","textures/gui/air_wordmark.png");

    public static void wordmark(GuiGraphicsExtractor g,int x,int y,int width,int tint) {
        if (AirUi.impasto()) {
            Impasto.wordmark(g,x,y,width,tint);
            return;
        }
        g.blit(AirShapes.art(),BRAND,x,y,0f,0f,width,Math.round(width*56/220f),1760,448,1760,448,tint);
    }

    public void draw(GuiGraphicsExtractor g, int x, int y, int size, int tint) {
        g.blit(AirShapes.icon(), ATLAS, x, y, (ordinal()%8)*96f, (ordinal()/8)*96f,
                size, size, 96, 96, 768, 768, tint);
    }
}
