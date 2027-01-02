package com.combatexpanded.client;

import com.combatexpanded.CombatExpanded;
import com.combatexpanded.client.particle.SpraySmokeParticle;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.particle.v1.ParticleProviderRegistry;
import net.minecraft.client.renderer.entity.EntityRenderers;
import net.minecraft.client.renderer.entity.NoopRenderer;

/** Client-only setup: the flying cloud is invisible itself and is drawn by its smoke particles. */
public final class CombatExpandedClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        EntityRenderers.register(CombatExpanded.SPRAY_CLOUD, NoopRenderer::new);
        ParticleProviderRegistry.getInstance().register(
            CombatExpanded.SPRAY_SMOKE,
            sprites -> new SpraySmokeParticle.Provider(sprites));
    }
}
