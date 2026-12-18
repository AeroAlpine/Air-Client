package pingplus.voicechat.client.gui;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.MapColor;
import org.joml.Matrix3x2f;
import pingplus.voicechat.client.gui.air.AirControls;
import pingplus.voicechat.client.gui.air.AirUi;

import static pingplus.voicechat.client.gui.air.AirCanvas.*;
import static pingplus.voicechat.client.gui.air.AirIcon.*;

/** A rotating relief built from the surface height and map colors of loaded chunks only. */
final class DimensionMap {
    private static final int SIDE=21, HALF=SIDE/2;
    private static final float UNIT=5.45f, SLOPE=.57f;
    private int angle=option("angle",35,359), zoom=option("zoom",0,3), grabbed;
    private long nextSample;
    private Surface surface;

    private static int option(String key,int initial,int max) {
        try { return Math.clamp(Integer.parseInt(AirUi.preference("dimension.map."+key,""+initial)),0,max); }
        catch (NumberFormatException ignored) { return initial; }
    }

    private void zoom(int step) {
        zoom=Math.clamp(zoom+step,0,3);
        AirUi.preferenceChanged("dimension.map.zoom",""+zoom);
        surface=null;
    }

    void draw(AirControls ui,int x,int y) {
        var c=ui.c;
        var mc=Minecraft.getInstance();
        if (mc.level==null || mc.player==null) {
            c.icon(WORLD,x-18,y+66,36,ICE);
            c.center("Join a world to see terrain",x,y+106,BODY,false,TEXT);
            return;
        }
        long now=System.nanoTime();
        if (surface==null || now>=nextSample) {
            surface=sample(mc,1<<zoom);
            nextSample=now+200_000_000L;
        }
        c.text("SURFACE",x-81,y+8,CAPTION,true,SECONDARY);
        c.right((SIDE<<zoom)+" × "+(SIDE<<zoom)+" m",x+81,y+8,CAPTION,true,ICE);
        int cy=y+91;
        var pose=new Matrix3x2f(c.g.pose());
        var bounds=new ScreenRectangle(x-83,cy-74,166,148).transformMaxBounds(pose);
        c.g.guiRenderState.addGuiElement(new Relief(pose,x,cy,angle,surface,c.opacity,bounds));
        c.g.nextStratum();
        double a=Math.toRadians(angle);
        int nx=x+(int)(78*Math.sin(a)), ny=cy-(int)(64*Math.cos(a));
        c.box(nx-7,ny-7,14,14,7,0xdd112441);
        c.center("N",nx,ny,CAPTION,true,TEXT);
        float marker=cy-surface.height[HALF*SIDE+HALF];
        c.box(x-1,marker-15,2,16,1,ICE);
        c.box(x-5,marker-19,10,10,5,0xff14263a);
        c.box(x-3,marker-17,6,6,3,ICE);
        ui.hit("map/rotate","Drag to turn the map",x-84,y+19,168,148,null,null,(mx,my,down)->{
            if (!down) {
                angle=Math.floorMod(angle+(mx-grabbed)*2,360);
                AirUi.preferenceChanged("dimension.map.angle",""+angle);
            }
            grabbed=mx;
        },n->{ angle=Math.floorMod(angle+n*5,360); AirUi.preferenceChanged("dimension.map.angle",""+angle); });
        ui.button("map/out","",MINUS,x-82,y+174,22,22,zoom==3?MUTED:TEXT,"Zoom out",()->zoom(1));
        ui.button("map/in","",PLUS,x+60,y+174,22,22,zoom==0?MUTED:TEXT,"Zoom in",()->zoom(-1));
        String coords=mc.player.getBlockX()+"  /  "+mc.player.getBlockZ();
        c.center(c.fit(coords,114,BODY,true),x,y+185,BODY,true,TEXT);
    }

    private record Surface(float[] height,int[] color,float floor) {}

    private static Surface sample(Minecraft mc,int stride) {
        var level=mc.level;
        var pos=new BlockPos.MutableBlockPos();
        float[] height=new float[SIDE*SIDE];
        int[] color=new int[height.length];
        int min=Integer.MAX_VALUE, max=Integer.MIN_VALUE;
        for (int i=0;i<height.length;i++) {
            int x=mc.player.getBlockX()+(i%SIDE-HALF)*stride;
            int z=mc.player.getBlockZ()+(i/SIDE-HALF)*stride;
            var chunk=level.getChunk(x>>4,z>>4,ChunkStatus.FULL,false);
            if (chunk==null) continue;
            int y=chunk.getHeight(Heightmap.Types.WORLD_SURFACE,x,z);
            if (y<level.getMinY()) continue;
            pos.set(x,y,z);
            var material=chunk.getBlockState(pos).getMapColor(level,pos);
            if (material==MapColor.NONE) material=MapColor.STONE;
            color[i]=material.calculateARGBColor(MapColor.Brightness.NORMAL);
            min=Math.min(min,y);
            max=Math.max(max,y);
            height[i]=y;
        }
        if (min>max) return new Surface(height,color,0);
        float scale=Math.min(UNIT/stride,36f/Math.max(1,max-min));
        for (int i=0;i<height.length;i++)
            if (color[i]!=0) height[i]=(height[i]-(min+max)*.5f)*scale;
        return new Surface(height,color,-6-(max-min)*.5f*scale);
    }

    /** Rotate the grid by whole quadrants first, then draw from the far corner towards the camera.
     * Emit one mesh for all tops and exposed side walls, with no per-block GUI state. */
    private record Relief(Matrix3x2f pose,int x,int y,int angle,Surface surface,float opacity,
                          ScreenRectangle bounds) implements GuiElementRenderState {
        @Override public RenderPipeline pipeline() { return RenderPipelines.GUI; }
        @Override public TextureSetup textureSetup() { return TextureSetup.noTexture(); }
        @Override public ScreenRectangle scissorArea() { return null; }

        private int index(int i,int j) {
            return switch (angle/90) {
                case 1 -> (SIDE-1-i)*SIDE+j;
                case 2 -> (SIDE-1-j)*SIDE+SIDE-1-i;
                case 3 -> i*SIDE+SIDE-1-j;
                default -> j*SIDE+i;
            };
        }

        private float height(int i,int j) {
            if (i>=SIDE || j>=SIDE) return surface.floor;
            int k=index(i,j);
            return surface.color[k]==0?surface.floor:surface.height[k];
        }

        @Override public void buildVertices(VertexConsumer out) {
            double a=Math.toRadians(angle%90);
            float cos=UNIT*(float)Math.cos(a), sin=UNIT*(float)Math.sin(a);
            for (int j=0;j<SIDE;j++) for (int i=0;i<SIDE;i++) {
                int k=index(i,j), col=surface.color[k];
                if (col==0) continue;
                float ux=i-HALF-.5f,uz=j-HALF-.5f, h=surface.height[k];
                float left=x+ux*cos-uz*sin, top=y+(ux*sin+uz*cos)*SLOPE-h;
                quad(out,left,top,cos,sin*SLOPE,-sin,cos*SLOPE,alpha(col,opacity));
                float south=h-height(i,j+1),east=h-height(i+1,j);
                if (south>0) quad(out,left-sin,top+cos*SLOPE,cos,sin*SLOPE,0,south,
                        alpha(blend(col,0xff101e38,.32f),opacity));
                if (east>0) quad(out,left+cos-sin,top+(cos+sin)*SLOPE,sin,-cos*SLOPE,0,east,
                        alpha(blend(col,0xff101e38,.57f),opacity));
            }
        }

        private void quad(VertexConsumer out,float x,float y,float ux,float uy,float vx,float vy,int color) {
            out.addVertexWith2DPose(pose,x,y).setColor(color);
            out.addVertexWith2DPose(pose,x+vx,y+vy).setColor(color);
            out.addVertexWith2DPose(pose,x+vx+ux,y+vy+uy).setColor(color);
            out.addVertexWith2DPose(pose,x+ux,y+uy).setColor(color);
        }
    }
}
