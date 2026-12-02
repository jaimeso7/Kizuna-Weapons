package com.example.kataaddon;

import net.pglol.kata.Fighting;
import net.pglol.kata.api.KataAddon;
import net.pglol.kata.api.KataApi;

/** Both sides. Styles, animations and the module card load from resources/kata/ on their own. */
public final class ExampleAddon implements KataAddon {
    @Override
    public void init() {
        // Every strike that lands, on the server: here, the rising flame sets them alight.
        KataApi.onLanded((by, target, move, part, power, down) -> {
            if (move.id().equals("ember:rising_flame")) target.setOnFireFor(2);
        });
    }

    /** For a power or a weapon: play an animation on someone, for everyone near to see (server side). */
    static void flourish(net.minecraft.entity.LivingEntity e) {
        KataApi.play(e, "example_addon:rising_flame");
    }

    static Fighting.Move flame() {
        return Fighting.byId("ember:rising_flame");
    }
}
