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
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.game.ServerboundCustomPayloadPacket;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.world.level.block.Block;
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
        assertSame(block, BuiltInRegistries.BLOCK.get(id));
        assertSame(block.asItem(), BuiltInRegistries.ITEM.get(id));
        assertSame(CopperBeaconBlockEntity.TYPE, BuiltInRegistries.BLOCK_ENTITY_TYPE.get(id));
        assertSame(CopperBeaconScreenHandler.TYPE, BuiltInRegistries.MENU.get(id));
        for (var state : block.getStateDefinition().getPossibleStates()) {
            assertSame(state, Block.stateById(Block.getId(state)));
        }
    }

    @Test
    void gameRendererAcceptsViewEffectsHook() throws ClassNotFoundException {
        // 在 Loader 启用混入后加载类，实际检查目标方法和矩阵参数是否匹配。
        Class<?> renderer = net.minecraft.client.renderer.GameRenderer.class;
        assertSame(renderer, Class.forName(renderer.getName(), false, renderer.getClassLoader()));
    }

    @Test
    void glintDoesNotCreateAnotherPhysicalSurface() {
        var provider = new RemixVertexConsumerProvider();
        provider.beginEntity();
        for (var layer : List.of(RenderType.glint(), RenderType.glintTranslucent(), RenderType.entityGlint(),
                RenderType.entityGlintDirect(), RenderType.armorEntityGlint(),
                RenderType.entityCutout(FabricContent.id("textures/item/test.png")))) {
            var buffer = provider.getBuffer(layer);
            buffer.vertex(0, 0, 0);
            buffer.vertex(0, 1, 0);
            buffer.vertex(1, 1, 0);
            buffer.vertex(1, 0, 0);
        }
        var layers = provider.endEntity();
        assertEquals(1, layers.size());
        assertEquals("textures/item/test.png", layers.getFirst().consumer().getTextureId().getPath());
    }

    @Test
    void vanillaRepositoriesFindBothResourcesAndData(@TempDir Path assets) {
        var client = new PackRepository(new ClientPackSource(assets));
        client.reload();
        assertEquals(List.of("vanilla", "fabric"), List.copyOf(client.getSelectedIds()));
        try (var pack = client.getPack("fabric").open()) {
            assertNotNull(pack.getResource(PackType.CLIENT_RESOURCES, FabricContent.id("lang/zh_cn.json")));
            assertNotNull(pack.getResource(PackType.CLIENT_RESOURCES,
                    FabricContent.id("shaders/core/rain_refraction.json")));
        }
        var server = ServerPacksSource.createPackRepository(assets);
        server.reload();
        try (var pack = server.getPack("fabric").open()) {
            assertNotNull(pack.getResource(PackType.SERVER_DATA, FabricContent.id("recipes/copper_beacon.json")));
        }
    }

    @Test
    void clientMixinsApplyWithoutOpeningAWindow() throws Exception {
        for (String type : List.of("Minecraft", "Options", "gui.screens.OptionsScreen",
                "multiplayer.ClientLevel", "multiplayer.ClientPacketListener",
                "model.geom.LayerDefinitions", "renderer.GameRenderer", "renderer.LevelRenderer",
                "renderer.ShaderInstance", "particle.ParticleEngine", "renderer.chunk.ChunkRenderDispatcher$RenderChunk", "renderer.chunk.ChunkRenderDispatcher$RenderChunk$RebuildTask", "renderer.chunk.RenderChunkRegion", "model.geom.ModelPart")) {
            Class.forName("net.minecraft.client." + type, false, getClass().getClassLoader());
        }
    }

    @Test
    void vanillaPacketsRoundTripBothDirections() {
        var bytes = new FriendlyByteBuf(Unpooled.buffer());
        try {
            var edit = new CopperBeaconUpdatePayload(
                    17, CopperBeaconUpdatePayload.Field.PITCH_POSITION, -13.25f);
            edit.write(bytes);
            var request = new ServerboundCustomPayloadPacket(CopperBeaconUpdatePayload.ID, bytes);
            var wire = new FriendlyByteBuf(Unpooled.buffer());
            try {
                request.write(wire);
                var received = new ServerboundCustomPayloadPacket(wire);
                assertEquals(CopperBeaconUpdatePayload.ID, received.getIdentifier());
                var data = received.getData();
                try {
                    assertEquals(edit, CopperBeaconUpdatePayload.read(data));
                    assertEquals(0, data.readableBytes());
                } finally {
                    data.release();
                }
                bytes.clear();
                wire.clear();
                var position = new BeaconPositionPayload(new BlockPos(-123, 54, 67));
                position.write(bytes);
                new ClientboundCustomPayloadPacket(BeaconPositionPayload.ID, bytes).write(wire);
                var response = new ClientboundCustomPayloadPacket(wire);
                assertEquals(BeaconPositionPayload.ID, response.getIdentifier());
                var copy = response.getData();
                try {
                    assertEquals(position, BeaconPositionPayload.read(copy));
                    assertEquals(0, copy.readableBytes());
                } finally {
                    copy.release();
                }
            } finally {
                wire.release();
            }
        } finally {
            bytes.release();
        }
    }
}
