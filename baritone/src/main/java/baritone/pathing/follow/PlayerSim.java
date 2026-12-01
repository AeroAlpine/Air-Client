package baritone.pathing.follow;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.ArrayList;
import java.util.List;

/**
 * Air Client: a copy of the vanilla player movement (LocalPlayer.aiStep / LivingEntity.travel /
 * Entity.collide / Player.maybeBackOffFromEdge) for normal blocks, no fluids, no effects except
 * the ones read from the player (speed, jump power). The path follower tries its key choices on
 * it a second ahead before pressing anything: what Baritone's movements guessed per case (brake
 * here, sneak there) is computed instead.
 */
public final class PlayerSim {

    /** One simulated player state (feet position = bottom centre of the box). */
    public static final class State {
        public double x, y, z, vx, vy, vz;
        public float yaw;
        public boolean onGround, sprinting, hCollision;
        public int sneakHold;
        public float fallDistance;

        public static State from(LocalPlayer player) {
            State state = new State();
            state.x = player.getX();
            state.y = player.getY();
            state.z = player.getZ();
            var velocity = player.getDeltaMovement();
            state.vx = velocity.x;
            state.vy = velocity.y;
            state.vz = velocity.z;
            state.yaw = player.getYRot();
            state.onGround = player.onGround();
            state.sprinting = player.isSprinting();
            state.hCollision = player.horizontalCollision;
            state.fallDistance = (float) player.fallDistance;
            return state;
        }

        public State copy() {
            State s = new State();
            s.x = x; s.y = y; s.z = z; s.vx = vx; s.vy = vy; s.vz = vz;
            s.yaw = yaw; s.onGround = onGround; s.sprinting = sprinting; s.hCollision = hCollision;
            s.sneakHold = sneakHold; s.fallDistance = fallDistance;
            return s;
        }

        public double speed() {
            return Math.sqrt(vx * vx + vz * vz);
        }
    }

    /** Keys of one tick. forward/strafe in -1..1 (strafe > 0 = left, like vanilla's xxa). */
    public static final class Keys {
        public int forward, strafe;
        public boolean jump, sneak, sprint;
    }

    private static final double HALF = 0.3, HEIGHT = 1.8;

    private final Level level;
    /** Base movement speed without the sprint bonus (attribute value). */
    public final double moveSpeed;
    public final double jumpPower;
    public final double gravity;
    public final float stepHeight;
    public final double sneakFactor;
    private final Long2ObjectOpenHashMap<VoxelShape> shapes = new Long2ObjectOpenHashMap<>();
    private final BlockPos.MutableBlockPos mutable = new BlockPos.MutableBlockPos();

    public PlayerSim(Level level, double moveSpeed, double jumpPower, double gravity, float stepHeight, double sneakFactor) {
        this.level = level;
        this.moveSpeed = moveSpeed;
        this.jumpPower = jumpPower;
        this.gravity = gravity;
        this.stepHeight = stepHeight;
        this.sneakFactor = sneakFactor;
    }

    public static PlayerSim from(LocalPlayer player) {
        double speed = player.getAttributeValue(Attributes.MOVEMENT_SPEED);
        if (player.isSprinting()) speed /= 1.3;
        double jump = player.getAttributeValue(Attributes.JUMP_STRENGTH) + player.getJumpBoostPower();
        return new PlayerSim(player.level(), speed, jump, player.getAttributeValue(Attributes.GRAVITY),
                player.maxUpStep(), player.getAttributeValue(Attributes.SNEAKING_SPEED));
    }

    /** The block's collision shape, moved into place; cached for this tick. */
    public VoxelShape shapeAt(int x, int y, int z) {
        long key = BlockPos.asLong(x, y, z);
        VoxelShape s = shapes.get(key);
        if (s == null) {
            mutable.set(x, y, z);
            VoxelShape raw = level.getBlockState(mutable).getCollisionShape(level, mutable);
            s = raw.isEmpty() ? Shapes.empty() : raw.move(x, y, z);
            shapes.put(key, s);
        }
        return s;
    }

    private List<VoxelShape> collidersIn(AABB box) {
        List<VoxelShape> list = new ArrayList<>(8);
        int x0 = Mth.floor(box.minX - 1.0E-7), x1 = Mth.floor(box.maxX + 1.0E-7);
        int y0 = Mth.floor(box.minY - 1.0E-7) - 1, y1 = Mth.floor(box.maxY + 1.0E-7); // -1: fences, walls
        int z0 = Mth.floor(box.minZ - 1.0E-7), z1 = Mth.floor(box.maxZ + 1.0E-7);
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                for (int y = y0; y <= y1; y++) {
                    VoxelShape s = shapeAt(x, y, z);
                    if (!s.isEmpty() && s.bounds().intersects(box)) list.add(s);
                }
            }
        }
        return list;
    }

    private boolean noCollision(AABB box) {
        int x0 = Mth.floor(box.minX), x1 = Mth.floor(box.maxX);
        int y0 = Mth.floor(box.minY) - 1, y1 = Mth.floor(box.maxY);
        int z0 = Mth.floor(box.minZ), z1 = Mth.floor(box.maxZ);
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                for (int y = y0; y <= y1; y++) {
                    VoxelShape s = shapeAt(x, y, z);
                    if (s.isEmpty()) continue;
                    for (AABB part : s.toAabbs()) {
                        if (part.intersects(box)) return false;
                    }
                }
            }
        }
        return true;
    }

    /** True if a block (top) is under the given foot point within 0.6 blocks. */
    public boolean floorUnder(double x, double y, double z) {
        return !noCollision(new AABB(x - 0.05, y - 0.6, z - 0.05, x + 0.05, y - 1.0E-4, z + 0.05));
    }

    public static AABB box(double x, double y, double z) {
        return new AABB(x - HALF, y, z - HALF, x + HALF, y + HEIGHT, z + HALF);
    }

    /** One game tick of the local player with these keys; the yaw is already turned. */
    public void step(State s, Keys k) {
        // (no sneaking in the air: PlayerMovementInput.sneakInAir)
        boolean sneak = (k.sneak || s.sneakHold > 0) && s.onGround;
        if (s.sneakHold > 0) s.sneakHold--;
        // sprint (LocalPlayer.aiStep): needs W, no sneak, stops on running into a wall
        boolean wantSprint = k.sprint && k.forward > 0 && !sneak;
        if (!wantSprint || s.hCollision) s.sprinting = false;
        else s.sprinting = true;
        // tiny speeds are cut (LivingEntity.aiStep)
        if (Math.abs(s.vx) < 0.003) s.vx = 0;
        if (Math.abs(s.vy) < 0.003) s.vy = 0;
        if (Math.abs(s.vz) < 0.003) s.vz = 0;
        // input (LocalPlayer.modifyInput)
        double ix = k.strafe, iz = k.forward;
        double len = Math.sqrt(ix * ix + iz * iz);
        if (len > 0) {
            ix *= 0.98; iz *= 0.98;
            if (sneak) { ix *= sneakFactor; iz *= sneakFactor; }
            double l = Math.sqrt(ix * ix + iz * iz);
            double dx = Math.abs(ix / l), dz = Math.abs(iz / l);
            double tan = dz > dx ? dx / dz : dz / dx;
            double m = Math.min(l * Math.sqrt(1 + tan * tan), 1.0);
            ix = ix / l * m; iz = iz / l * m;
        }
        // jump
        if (k.jump && s.onGround) {
            s.vy = Math.max(jumpPower, s.vy);
            if (s.sprinting) {
                float a = s.yaw * Mth.DEG_TO_RAD;
                s.vx += -Mth.sin(a) * 0.2;
                s.vz += Mth.cos(a) * 0.2;
            }
        }
        // travel
        boolean ground = s.onGround;
        double speed = ground ? moveSpeed * (s.sprinting ? 1.3 : 1.0) : (s.sprinting ? 0.025999999F : 0.02F);
        double il = ix * ix + iz * iz;
        if (il > 1.0E-7) {
            double sx = ix, sz = iz;
            if (il > 1.0) { double n = Math.sqrt(il); sx /= n; sz /= n; }
            sx *= speed; sz *= speed;
            float sin = Mth.sin(s.yaw * Mth.DEG_TO_RAD), cos = Mth.cos(s.yaw * Mth.DEG_TO_RAD);
            s.vx += sx * cos - sz * sin;
            s.vz += sz * cos + sx * sin;
        }
        move(s, sneak);
        double friction = ground ? 0.6 * 0.91 : 0.91;
        s.vx *= friction;
        s.vz *= friction;
        s.vy = (s.vy - gravity) * 0.98;
    }

    private void move(State s, boolean sneak) {
        double mx = s.vx, my = s.vy, mz = s.vz;
        if (sneak && my <= 0 && (s.onGround || s.fallDistance < stepHeight)) {
            double[] d = backOffFromEdge(s, mx, mz);
            mx = d[0]; mz = d[1];
        }
        AABB bb = box(s.x, s.y, s.z);
        double[] r = collide(bb, mx, my, mz, s.onGround);
        boolean xc = r[0] != mx, yc = r[1] != my, zc = r[2] != mz;
        s.x += r[0]; s.y += r[1]; s.z += r[2];
        s.hCollision = xc || zc;
        s.onGround = yc && my < 0;
        if (s.onGround) s.fallDistance = 0;
        else if (r[1] < 0) s.fallDistance -= (float) r[1];
        if (xc) s.vx = 0;
        if (zc) s.vz = 0;
        if (yc) s.vy = 0;
    }

    private boolean canFallAtLeast(State s, double dx, double dz, double minHeight) {
        AABB b = box(s.x, s.y, s.z);
        return noCollision(new AABB(b.minX + 1.0E-7 + dx, b.minY - minHeight - 1.0E-7, b.minZ + 1.0E-7 + dz,
                b.maxX - 1.0E-7 + dx, b.minY, b.maxZ - 1.0E-7 + dz));
    }

    private double[] backOffFromEdge(State s, double dx, double dz) {
        double h = stepHeight;
        double stepX = Math.signum(dx) * 0.05, stepZ = Math.signum(dz) * 0.05;
        while (dx != 0 && canFallAtLeast(s, dx, 0, h)) {
            if (Math.abs(dx) <= 0.05) { dx = 0; break; }
            dx -= stepX;
        }
        while (dz != 0 && canFallAtLeast(s, 0, dz, h)) {
            if (Math.abs(dz) <= 0.05) { dz = 0; break; }
            dz -= stepZ;
        }
        while (dx != 0 && dz != 0 && canFallAtLeast(s, dx, dz, h)) {
            if (Math.abs(dx) <= 0.05) dx = 0; else dx -= stepX;
            if (Math.abs(dz) <= 0.05) dz = 0; else dz -= stepZ;
        }
        return new double[]{dx, dz};
    }

    private double[] collide(AABB bb, double mx, double my, double mz, boolean onGround) {
        if (mx == 0 && my == 0 && mz == 0) return new double[]{0, 0, 0};
        List<VoxelShape> cs = collidersIn(bb.expandTowards(mx, my, mz));
        double[] r = collideWith(bb, mx, my, mz, cs);
        boolean xc = r[0] != mx, yc = r[1] != my, zc = r[2] != mz;
        boolean landed = yc && my < 0;
        if (stepHeight > 0 && (landed || onGround) && (xc || zc)) {
            AABB grounded = landed ? bb.move(0, r[1], 0) : bb;
            AABB up = grounded.expandTowards(mx, stepHeight, mz);
            if (!landed) up = up.expandTowards(0, -1.0E-5F, 0);
            List<VoxelShape> ucs = collidersIn(up);
            float skip = (float) r[1];
            List<Float> cands = new ArrayList<>(4);
            for (VoxelShape c : ucs) {
                for (double coord : c.getCoords(Direction.Axis.Y)) {
                    float rel = (float) (coord - grounded.minY);
                    if (rel < 0 || rel == skip) continue;
                    if (rel > stepHeight) break;
                    if (!cands.contains(rel)) cands.add(rel);
                }
            }
            cands.sort(null);
            double hd = r[0] * r[0] + r[2] * r[2];
            for (float h : cands) {
                double[] st = collideWith(grounded, mx, h, mz, ucs);
                if (st[0] * st[0] + st[2] * st[2] > hd) {
                    double toGround = bb.minY - grounded.minY;
                    return new double[]{st[0], st[1] - toGround, st[2]};
                }
            }
        }
        return r;
    }

    private static double[] collideWith(AABB bb, double mx, double my, double mz, List<VoxelShape> cs) {
        if (cs.isEmpty()) return new double[]{mx, my, mz};
        double rx = 0, ry = 0, rz = 0;
        // Direction.axisStepOrder: Y first, then the bigger of X / Z
        if (my != 0) ry = Shapes.collide(Direction.Axis.Y, bb, cs, my);
        boolean xFirst = Math.abs(mx) >= Math.abs(mz);
        if (xFirst) {
            if (mx != 0) rx = Shapes.collide(Direction.Axis.X, bb.move(0, ry, 0), cs, mx);
            if (mz != 0) rz = Shapes.collide(Direction.Axis.Z, bb.move(rx, ry, 0), cs, mz);
        } else {
            if (mz != 0) rz = Shapes.collide(Direction.Axis.Z, bb.move(0, ry, 0), cs, mz);
            if (mx != 0) rx = Shapes.collide(Direction.Axis.X, bb.move(0, ry, rz), cs, mx);
        }
        return new double[]{rx, ry, rz};
    }
}
