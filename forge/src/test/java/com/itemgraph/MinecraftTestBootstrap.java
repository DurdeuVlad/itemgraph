package com.itemgraph;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraftforge.fml.loading.LoadingModList;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

import java.util.List;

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
            if (LoadingModList.get() == null) {
                LoadingModList.of(List.of(), List.of(), null);
            }
            SharedConstants.tryDetectVersion();
            try {
                Bootstrap.bootStrap();
            } catch (Throwable loaderStepOutsideTheGame) {
                // The vanilla registries are ready by the time Forge's own steps need a real launch.
                System.err.println("Minecraft bootstrap stopped early: " + loaderStepOutsideTheGame);
                loaderStepOutsideTheGame.printStackTrace();
            }
        }
    }
}
