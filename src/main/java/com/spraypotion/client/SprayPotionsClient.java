package com.spraypotion.client;

import com.spraypotion.SprayPotions;
import com.spraypotion.client.particle.SpraySmokeParticle;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.particle.v1.ParticleProviderRegistry;
import net.minecraft.client.renderer.entity.EntityRenderers;
import net.minecraft.client.renderer.entity.NoopRenderer;

/** Client-only setup: the flying cloud is invisible itself and is drawn by its smoke particles. */
public final class SprayPotionsClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        EntityRenderers.register(SprayPotions.SPRAY_CLOUD, NoopRenderer::new);
        ParticleProviderRegistry.getInstance().register(
            SprayPotions.SPRAY_SMOKE,
            sprites -> new SpraySmokeParticle.Provider(sprites));
    }
}
