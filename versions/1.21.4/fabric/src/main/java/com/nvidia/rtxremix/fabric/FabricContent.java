/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.fabric;

import com.nvidia.rtxremix.minecraft.ResourceIds;
import com.nvidia.rtxremix.minecraft.MinecraftPlatform;
import com.nvidia.rtxremix.minecraft.block.CopperBeaconBlock;
import com.nvidia.rtxremix.minecraft.block.CopperBeaconBlockEntity;
import com.nvidia.rtxremix.minecraft.block.CopperBeaconScreenData;
import com.nvidia.rtxremix.minecraft.block.CopperBeaconScreenHandler;
import com.nvidia.rtxremix.minecraft.particle.rapids.RapidFoamParticles;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.flag.FeatureFlags;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;

/** 在原版建好所有内置条目后追加内容，保持原版的数字 ID 不变。 */
public final class FabricContent {
    private FabricContent() {
    }

    public static void register() {
        ResourceLocation beaconId = id(CopperBeaconBlock.ID);
        var block = Registry.register(BuiltInRegistries.BLOCK, beaconId, CopperBeaconBlock.INSTANCE);
        // 原版在 Blocks 的静态初始化阶段建立状态索引，后注册的方块需要补全索引和缓存。
        for (var state : block.getStateDefinition().getPossibleStates()) {
            if (Block.BLOCK_STATE_REGISTRY.getId(state) < 0) {
                Block.BLOCK_STATE_REGISTRY.add(state);
                state.initCache();
            }
        }
        BlockItem item = Registry.register(BuiltInRegistries.ITEM, beaconId,
                new BlockItem(block, new Item.Properties().setId(ResourceKey.create(Registries.ITEM, beaconId)).useBlockDescriptionPrefix()));
        item.registerBlocks(Item.BY_BLOCK, item);
        Registry.register(BuiltInRegistries.BLOCK_ENTITY_TYPE, beaconId, CopperBeaconBlockEntity.TYPE);

        MenuType<CopperBeaconScreenHandler> menuType =
                new MenuType<>(FabricContent::createClientMenu, FeatureFlags.VANILLA_SET);
        CopperBeaconScreenHandler.installType(menuType);
        Registry.register(BuiltInRegistries.MENU, beaconId, menuType);
        Registry.register(BuiltInRegistries.PARTICLE_TYPE, id("rapid_foam"), RapidFoamParticles.RAPID_FOAM);
        Registry.register(BuiltInRegistries.PARTICLE_TYPE, id("rapid_foam_dot"), RapidFoamParticles.RAPID_FOAM_DOT);
        Registry.register(BuiltInRegistries.PARTICLE_TYPE, id("rapid_mist"), RapidFoamParticles.RAPID_MIST);
    }

    // 只有客户端主线程读写。服务端直接通过方块实体创建菜单，不经过 MenuType 的工厂。
    private static CopperBeaconScreenData opening;

    public static void setOpening(CopperBeaconScreenData data) {
        opening = data;
    }

    private static CopperBeaconScreenHandler createClientMenu(int id, Inventory inventory) {
        CopperBeaconScreenData data = opening;
        opening = null;
        if (data == null) {
            throw new IllegalStateException("未收到服务端发送的铜信标位置");
        }
        return new CopperBeaconScreenHandler(id, inventory, data);
    }

    static ResourceLocation id(String path) {
        return ResourceIds.fromNamespaceAndPath(MinecraftPlatform.RESOURCE_NAMESPACE, path);
    }
}
