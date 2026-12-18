/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.fabric;

import com.nvidia.rtxremix.minecraft.block.CopperBeaconBlock;
import com.nvidia.rtxremix.minecraft.block.CopperBeaconBlockEntity;
import com.nvidia.rtxremix.minecraft.block.CopperBeaconScreenHandler;
import com.nvidia.rtxremix.minecraft.block.CopperBeaconUpdatePayload;
import com.nvidia.rtxremix.minecraft.entity.RemixVertexConsumerProvider;
import io.netty.buffer.Unpooled;
import java.nio.file.Path;
import java.util.List;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.SharedConstants;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.resources.ClientPackSource;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import net.minecraft.client.renderer.ShaderProgramConfig;
import net.minecraft.client.renderer.item.ClientItem;
import net.minecraft.client.renderer.item.ItemModels;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.validation.DirectoryValidator;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/** 在真实 Loader 环境中执行原版注册和网络编解码，不启动窗口或原生渲染器。 */
@Tag("fabric")
class FabricBootstrapTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void bootstrapRegistersBlocksAndMenuBeforeFreeze() {
        assertFalse(FabricLoader.getInstance().isModLoaded("fabric-api"));
        var id = FabricContent.id(CopperBeaconBlock.ID);
        var block = CopperBeaconBlock.INSTANCE;
        assertSame(block, BuiltInRegistries.BLOCK.getValue(id));
        assertSame(block.asItem(), BuiltInRegistries.ITEM.getValue(id));
        assertSame(CopperBeaconBlockEntity.TYPE, BuiltInRegistries.BLOCK_ENTITY_TYPE.getValue(id));
        assertSame(CopperBeaconScreenHandler.TYPE, BuiltInRegistries.MENU.getValue(id));
        for (var state : block.getStateDefinition().getPossibleStates()) {
            assertSame(state, Block.stateById(Block.getId(state)));
        }
    }

    @Test
    void glintDoesNotCreateAnotherPhysicalSurface() {
        var provider = new RemixVertexConsumerProvider();
        provider.beginEntity();
        for (var layer : List.of(RenderType.glint(), RenderType.glintTranslucent(), RenderType.entityGlint(),
                RenderType.armorEntityGlint(),
                RenderType.entityCutout(FabricContent.id("textures/item/test.png")))) {
            var buffer = provider.getBuffer(layer);
            buffer.addVertex(0, 0, 0);
            buffer.addVertex(0, 1, 0);
            buffer.addVertex(1, 1, 0);
            buffer.addVertex(1, 0, 0);
        }
        var layers = provider.endEntity();
        assertEquals(1, layers.size());
        assertEquals("textures/item/test.png", layers.getFirst().consumer().getTextureId().getPath());
    }

    @Test
    void vanillaRepositoriesFindBothResourcesAndData(@TempDir Path assets) {
        var client = new PackRepository(new ClientPackSource(assets, new DirectoryValidator(path -> false)));
        client.reload();
        assertEquals(List.of("vanilla", "fabric"), List.copyOf(client.getSelectedIds()));
        try (var pack = client.getPack("fabric").open()) {
            assertNotNull(pack.getResource(PackType.CLIENT_RESOURCES, FabricContent.id("lang/zh_cn.json")));
            assertNotNull(pack.getResource(PackType.CLIENT_RESOURCES,
                    FabricContent.id("shaders/core/rain_refraction.json")));
        }
        var server = ServerPacksSource.createVanillaTrustedRepository();
        server.reload();
        try (var pack = server.getPack("fabric").open()) {
            assertNotNull(pack.getResource(PackType.SERVER_DATA, FabricContent.id("recipe/copper_beacon.json")));
        }
    }

    // 将资源交给目标版本的编解码器，避免只检查文件存在而漏掉旧版配方和着色器格式。
    @Test
    void vanillaCodecsLoadCopperBeaconAndWeatherShader() throws Exception {
        String assets = "/assets/rtx-remix-renderer/";
        ItemModels.bootstrap();
        try (var reader = resource(assets + "items/copper_beacon.json")) {
            var item = ClientItem.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseReader(reader)).getOrThrow();
            assertNotNull(item.model());
        }
        try (var reader = resource("/data/rtx-remix-renderer/recipe/copper_beacon.json")) {
            var ops = net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY)
                    .createSerializationContext(JsonOps.INSTANCE);
            var recipe = Recipe.CODEC.parse(ops, JsonParser.parseReader(reader)).getOrThrow();
            assertEquals("copper_beacon", recipe.group());
        }
        try (var reader = resource(assets + "shaders/core/rain_refraction.json")) {
            var program = ShaderProgramConfig.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseReader(reader)).getOrThrow();
            assertEquals(FabricContent.id("core/rain_refraction"), program.vertex());
            assertEquals(program.vertex(), program.fragment());
        }
    }

    private InputStreamReader resource(String path) {
        var stream = getClass().getResourceAsStream(path);
        assertNotNull(stream, path);
        return new InputStreamReader(stream, StandardCharsets.UTF_8);
    }

    @Test
    void clientMixinsApplyWithoutOpeningAWindow() throws Exception {
        for (String type : List.of("Minecraft", "Options", "gui.screens.options.OptionsScreen",
                "multiplayer.ClientLevel", "multiplayer.ClientPacketListener",
                "model.geom.LayerDefinitions", "renderer.GameRenderer", "renderer.LevelRenderer",
                "renderer.ShaderManager", "renderer.ShaderProgram", "particle.ParticleEngine")) {
            Class.forName("net.minecraft.client." + type, false, getClass().getClassLoader());
        }
    }

    @Test
    void vanillaPacketsRoundTripBothDirections() {
        var bytes = new FriendlyByteBuf(Unpooled.buffer());
        try {
            var edit = new CopperBeaconUpdatePayload(
                    17, CopperBeaconUpdatePayload.Field.PITCH_POSITION, -13.25f);
            var serverbound = ServerboundCustomPayloadPacket.STREAM_CODEC;
            serverbound.encode(bytes, new ServerboundCustomPayloadPacket(edit));
            assertEquals(edit, serverbound.decode(bytes).payload());
            assertEquals(0, bytes.readableBytes());

            var buffer = new RegistryFriendlyByteBuf(bytes, RegistryAccess.EMPTY);
            var position = new BeaconPositionPayload(new BlockPos(-123, 54, 67));
            var clientbound = ClientboundCustomPayloadPacket.GAMEPLAY_STREAM_CODEC;
            clientbound.encode(buffer, new ClientboundCustomPayloadPacket(position));
            assertEquals(position, clientbound.decode(buffer).payload());
            assertEquals(0, buffer.readableBytes());
        } finally {
            bytes.release();
        }
    }
}
