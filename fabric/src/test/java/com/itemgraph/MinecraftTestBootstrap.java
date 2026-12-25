package com.itemgraph;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/**
 * Prepares Minecraft's registries before any test class touches them. On 1.20.1 a registry
 * class that loads too early fails for the rest of the test JVM, so this cannot depend on
 * which test class happens to run first. JUnit finds it through META-INF/services.
 */
public final class MinecraftTestBootstrap implements BeforeAllCallback {
    private static boolean started;

    @Override
    public void beforeAll(ExtensionContext context) {
        synchronized (MinecraftTestBootstrap.class) {
            if (started) return;
            started = true;
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
        }
    }
}
