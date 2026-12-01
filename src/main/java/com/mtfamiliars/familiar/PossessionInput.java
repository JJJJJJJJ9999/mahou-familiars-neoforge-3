package com.mtfamiliars.familiar;

import java.util.UUID;

/** Latest movement input sent by a player who is "experiencing" (remote controlling) a familiar. */
public class PossessionInput {
    public final UUID player;
    public float forward;
    public float strafe;
    public boolean jump;
    public boolean sneak;
    public float yaw;
    public float pitch;
    public long lastUpdate;
    public int attackCooldown;

    public PossessionInput(UUID player, float yaw, float pitch) {
        this.player = player;
        this.yaw = yaw;
        this.pitch = pitch;
    }
}
