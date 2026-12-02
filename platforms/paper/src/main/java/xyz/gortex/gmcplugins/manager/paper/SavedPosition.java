// Copyright (c) 2026 gortex — https://gortex.xyz — https://gortex.xyz/gmcplugins
// SPDX-License-Identifier: GPL-3.0-only
// gortex | https://g-world.fun

package xyz.gortex.gmcplugins.manager.paper;

import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;

final class SavedPosition {
    private SavedPosition() {}

    static String encode(Location location) {
        return location.getWorld().getUID() + "," + location.getX() + "," + location.getY() + ","
                + location.getZ() + "," + location.getYaw() + "," + location.getPitch();
    }

    static Location decode(Server server, String value) {
        if (value == null) {
            return null;
        }
        String[] parts = value.split(",", -1);
        if (parts.length != 6) {
            return null;
        }
        try {
            World world = server.getWorld(UUID.fromString(parts[0]));
            double x = Double.parseDouble(parts[1]);
            double y = Double.parseDouble(parts[2]);
            double z = Double.parseDouble(parts[3]);
            float yaw = Float.parseFloat(parts[4]);
            float pitch = Float.parseFloat(parts[5]);
            if (world == null || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                    || !Float.isFinite(yaw) || !Float.isFinite(pitch) || y < 0 || y >= world.getMaxHeight()
                    || Math.abs(x) > 30_000_000 || Math.abs(z) > 30_000_000) {
                return null;
            }
            return new Location(world, x, y, z, yaw, pitch);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }
}
