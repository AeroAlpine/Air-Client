/*
 * This file is part of Baritone.
 *
 * Baritone is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * Baritone is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with Baritone.  If not, see <https://www.gnu.org/licenses/>.
 */

package baritone.utils;

import baritone.api.utils.input.Input;
import baritone.pathing.path.PathExecutor;
import net.minecraft.client.player.ClientInput;
import net.minecraft.world.phys.Vec2;

public class PlayerMovementInput extends ClientInput {

    public static boolean miningApproach;

    private final InputOverrideHandler handler;

    PlayerMovementInput(InputOverrideHandler handler) {
        this.handler = handler;
    }

    @Override
    public void tick() {
        float leftImpulse = 0.0F;
        float forwardImpulse = 0.0F;
        boolean jumping = handler.isInputForcedDown(Input.JUMP); // oppa gangnam style

        boolean lavaEdge = baritone.pathing.movement.RouteSafety.brakingAtLava(handler.baritone.getPlayerContext().player());
        boolean up = !lavaEdge && handler.isInputForcedDown(Input.MOVE_FORWARD);
        if (up) {
            forwardImpulse++;
        }

        boolean down = !lavaEdge && handler.isInputForcedDown(Input.MOVE_BACK);
        if (down) {
            forwardImpulse--;
        }

        boolean left = !lavaEdge && handler.isInputForcedDown(Input.MOVE_LEFT);
        if (left) {
            leftImpulse++;
        }

        boolean right = !lavaEdge && handler.isInputForcedDown(Input.MOVE_RIGHT);
        if (right) {
            leftImpulse--;
        }

        var path = handler.baritone.getPathingBehavior().getCurrent();
        boolean miner = miningApproach && handler.baritone == baritone.api.BaritoneAPI.getProvider().getPrimaryBaritone();
        boolean held = handler.isInputForcedDown(Input.SNEAK)
                || miner && net.minecraft.client.Minecraft.getInstance().options.keyShift.isDown();
        boolean sneaking = lavaEdge || held && !sneakInAir() && !(miner && miningHeightChange(handler.baritone.getPlayerContext(), path));
        // Match KeyboardInput. LocalPlayer applies the sneak slowdown itself.
        this.moveVector = new Vec2(leftImpulse, forwardImpulse).normalized();
        boolean sprinting = path instanceof PathExecutor executor
                ? executor.isSprinting() : handler.isInputForcedDown(Input.SPRINT);

        this.keyPresses = new net.minecraft.world.entity.player.Input(up, down, left, right, jumping && !lavaEdge, sneaking, sprinting && !lavaEdge);
    }

    public static boolean miningHeightChange(baritone.api.utils.IPlayerContext ctx, baritone.api.pathing.path.IPathExecutor path) {
        if (path == null) return false;
        if (!ctx.player().onGround()) return true;
        var moves = path.getPath().movements();
        int index = path.getPosition();
        if (index < 0 || index >= moves.size()) return false;
        var move = moves.get(index);
        double landing = baritone.pathing.movement.MovementHelper.floorHeight(ctx, move.getDest());
        return move.getSrc().getY() != move.getDest().getY() || Math.abs(ctx.player().getY() - landing) > 0.05;
    }

    /**
     * Air Client: never sneak while falling or jumping (except on ladders / in water, where
     * sneaking holds the player). Sneak in mid-air was behind 88 of 91 server setbacks in the
     * path recorder logs: the player was pulled back up a block again and again before landing.
     * Placing blocks (the only real use of a mid-air sneak) is off for every bot.
     */
    private static boolean sneakInAir() {
        net.minecraft.client.player.LocalPlayer player = net.minecraft.client.Minecraft.getInstance().player;
        return player != null && !player.onGround() && !player.onClimbable()
                && !player.isInWater() && !player.isInLava()
                && !baritone.Baritone.settings().allowPlace.value;
    }
}
