package net.pglol.kata.api.client;

/**
 * An addon's way in on the client. List the class under {@code "entrypoints": {"kata_client": [...]}}
 * in the addon's fabric.mod.json; it's called once Kata Core's client is ready.
 */
public interface KataClientAddon {
    void initClient();
}
