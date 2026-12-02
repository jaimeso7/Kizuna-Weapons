package net.pglol.kata.api;

/**
 * An addon's way in (both sides). List the class in the addon's fabric.mod.json under
 * {@code "entrypoints": {"kata": ["your.Addon"]}}; it's called once Kata Core is ready, after the
 * addon's data files (styles, animations, module) are loaded.
 */
public interface KataAddon {
    void init();
}
