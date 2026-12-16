import java.awt.*;
import java.awt.geom.*;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

/** Regenerate the client icon atlas with "java tools/AirIcons.java" from the repository root.
 * Coordinates are on a 24-unit grid. Tile order matches AirIcon. */
final class AirIcons {
    static final int TILE = 96;
    static final BufferedImage atlas = new BufferedImage(TILE * 8, TILE * 8, BufferedImage.TYPE_INT_ARGB);
    static Graphics2D g;
    static int index;

    static void tile() {
        if (g != null) g.dispose();
        g = atlas.createGraphics();
        g.translate(index % 8 * TILE, index / 8 * TILE);
        g.scale(4,4);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
        g.setColor(Color.WHITE);
        g.setStroke(new BasicStroke(1.75f,BasicStroke.CAP_ROUND,BasicStroke.JOIN_ROUND));
        index++;
    }
    static void path(double... p) { g.draw(polygon(p)); }
    static Path2D polygon(double... p) {
        var shape = new Path2D.Double();
        shape.moveTo(p[0],p[1]);
        for(int i=2;i<p.length;i+=2) shape.lineTo(p[i],p[i+1]);
        return shape;
    }
    static void box(int x,int y,int w,int h,int r) { g.drawRoundRect(x,y,w,h,r*2,r*2); }
    static void ring(int x,int y,int r) { g.drawOval(x-r,y-r,2*r,2*r); }
    static void arc(int x,int y,int r,int a,int b) { g.drawArc(x-r,y-r,2*r,2*r,a,b); }
    static void dot(int x,int y) { g.fillOval(x-1,y-1,2,2); }
    static void wing() {
        g.setPaint(new GradientPaint(0,3,Color.WHITE,16,19,new Color(94,206,255)));
        g.fill(polygon(0,21,13,2,16.3,2,11.4,11.8,5.7,21));
        g.fill(polygon(17.2,4.7,23.5,21,18,21,14.4,10.5));
        g.setPaint(new GradientPaint(7,22,new Color(27,128,223),15,14,new Color(138,241,255)));
        g.fill(polygon(7.7,21,13.4,12.5,15,17));
    }

    // Render the actual glyph outlines once at eight pixels per design unit.
    // Avoid the in-game font atlas's glyph-size and oversampling limits.
    static void wordmark() throws Exception {
        var image = new BufferedImage(1760,448,BufferedImage.TYPE_INT_ARGB);
        g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS,RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        g.scale(8,8);
        var base = g.getTransform();
        g.translate(1,5);
        g.scale(2,2);
        wing();
        g.setTransform(base);
        var font = Font.createFont(Font.TRUETYPE_FONT,new File("src/client/resources/assets/voicechat/font/dmsans_bold.ttf")).deriveFont(40f);
        var outline = font.createGlyphVector(g.getFontRenderContext(),"Air Client").getOutline();
        var bounds = outline.getBounds2D();
        double ratio = 155 / bounds.getWidth();
        g.translate(60,27 - bounds.getCenterY()*ratio);
        g.scale(ratio,ratio);
        g.translate(-bounds.getX(),0);
        g.setColor(new Color(244,249,255));
        g.fill(outline);
        g.dispose();
        ImageIO.write(image,"png",new File("src/client/resources/assets/voicechat/textures/gui/air_wordmark.png"));
    }

    public static void main(String[] args) throws Exception {
        wordmark();
        g = null;
        tile(); wing();
        tile(); ring(10,10,7); path(15,15,21,21);
        tile(); path(6,6,18,18); path(6,18,18,6);
        tile(); for(int x:new int[]{3,14}) for(int y:new int[]{3,14}) box(x,y,7,7,2);
        tile(); path(12,2,15,8.5,22,9.5,17,14.5,18.3,21.5,12,18,5.7,21.5,7,14.5,2,9.5,9,8.5,12,2);
        tile(); arc(12,12,9,146,-300); path(3,3,3,8,8,8); path(12,7,12,12,16,14);
        tile(); box(2,4,20,14,3); path(8,21,16,21); path(12,18,12,21); path(6,9,10,9);
        tile(); path(2,12,6,7,10,5.5,14,5.5,18,7,22,12,18,17,14,18.5,10,18.5,6,17,2,12); ring(12,12,3);
        tile(); ring(12,7,4); arc(12,21,8,0,180);
        tile(); path(14,2,4,14,11,14,10,22,20,10,13,10,14,2);
        tile(); path(12,2,21,7,21,17,12,22,3,17,3,7,12,2); path(3,7,12,12,21,7); path(12,12,12,22);
        tile(); path(3,18,9,12,13,15,21,6); path(14,6,21,6,21,13);
        tile(); path(4,20,16,8); path(5,4,9,3,14,4,20,10,21,15,20,19,17,13,11,7,5,4);
        tile(); box(2,5,20,14,3); for(int y:new int[]{9,12}) for(int x=6;x<21;x+=4) dot(x,y); path(8,16,16,16);
        tile(); path(3,9,3,4,9,4); path(15,4,21,4,21,9); path(21,15,21,20,15,20); path(9,20,3,20,3,15); box(8,9,8,6,1);
        tile(); path(3,7,12,3,21,7,12,11,3,7); path(3,12,12,16,21,12); path(3,17,12,21,21,17);
        tile(); box(9,3,6,12,3); arc(12,11,7,180,180); path(12,18,12,21); path(9,21,15,21);
        tile(); arc(12,12,9,122,296); path(12,2,12,11);
        tile(); path(4,12,20,12); path(14,6,20,12,14,18);
        tile(); path(9,6,15,12,9,18);
        tile(); path(6,9,12,15,18,9);
        tile(); path(4,12,10,18,20,6);
        tile(); path(4,9,15,9,19,11,20,14,19,17,16,19,10,19); path(9,4,4,9,9,14);
        tile(); ring(12,12,7); path(12,2,12,6); path(12,18,12,22); path(2,12,6,12); path(18,12,22,12); dot(12,12);
        tile(); for(int y:new int[]{6,12,18}) { int x=y==12?16:8; path(3,y,x-2,y); ring(x,y,2); path(x+2,y,21,y); }
        tile(); ring(12,12,9); g.drawOval(8,3,8,18); path(3,12,21,12);
        tile(); ring(12,12,9); path(12,7,12,17); path(7,12,17,12);
        tile(); box(3,4,18,16,2); path(3,9,21,9); path(9,9,9,20);
        tile(); path(2,5,13,5,13,8,21,8,21,20,2,20,2,5);
        tile(); path(12,2,21,8,18,19,12,22,6,19,3,8,12,2); path(3,8,12,14,21,8); path(12,14,12,22);
        tile(); ring(12,12,9); path(12,11,12,17); dot(12,7);
        tile(); path(4,8,20,8); path(6,9,7,21,17,21,18,9); path(9,8,9,4,15,4,15,8); path(10,12,10,17); path(14,12,14,17);
        tile(); path(2,13,6,13,9,5,14,19,17,10,19,13,22,13);
        tile(); box(3,4,18,16,3); path(3,10,21,10); path(8,4,8,10); path(16,4,16,10);
        tile(); ring(8,8,3); arc(8,19,6,0,180); arc(15,8,3,100,-215); arc(15,19,6,0,85);
        tile(); path(3,12,9,12,9,6,15,6,15,12,21,12); path(9,12,9,18,15,18,15,12); ring(12,12,10);
        tile(); path(3,16,3,21,21,21,21,16); path(12,3,12,15); path(7,10,12,15,17,10);
        tile(); ring(12,12,9); path(9,7,17,12,9,17,9,7);
        tile(); path(4,7,20,7); path(4,12,15,12); path(4,17,10,17);
        tile(); path(3,6,21,6); path(7,12,17,12); path(10,18,14,18);
        tile(); g.fill(polygon(12,1,15,8,23,9,17,15,19,23,12,19,5,23,7,15,1,9,9,8));
        tile(); ring(12,12,9); path(8,12,16,12);
        tile(); path(12,3,17,7,20,11,20,15,18,19,15,21,9,21,6,19,4,15,4,11,7,7,12,3);
        tile(); path(3,19,3,6,11,4,11,18,3,19); path(21,19,21,6,13,4,13,18,21,19);
        tile(); path(2,18,8,8,11,12,15,5,22,18,2,18); path(10,14,12,17);
        tile(); path(12,3,12,18); path(7,8,12,3,17,8); path(3,15,3,21,21,21,21,15);
        tile(); path(5,5,19,5,19,19,5,19,5,5); path(10,9,15,12,10,15,10,9);
        tile(); path(12,2,20,6,20,12,17,18,12,22,7,18,4,12,4,6,12,2); path(9,12,11,14,16,9);
        g.dispose();
        ImageIO.write(atlas,"png",new File("src/client/resources/assets/voicechat/textures/gui/air_icons.png"));
    }
}
