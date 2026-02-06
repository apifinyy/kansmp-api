package me.apifiny.kansmpapi.addon;

import me.apifiny.kansmpapi.KaNSMPApiMod;

public class HelloAddon implements KaNSMPAddon {
    @Override public String id() { return "hello"; }
    @Override public String name() { return "Hello Addon"; }

    @Override
    public void onEnable() {
        KaNSMPApiMod.LOGGER.info("Hello Addon enabled! (Addon system working)");
    }
}
