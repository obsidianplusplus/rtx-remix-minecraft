/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.mixin;

import com.nvidia.rtxremix.minecraft.terrain.BuiltChunkNeighbourhoodAccess;
import com.nvidia.rtxremix.minecraft.terrain.visibility.BuiltChunkStorageSectionAccess;
import com.nvidia.rtxremix.minecraft.terrain.NeighbourReflagFilter;
import com.nvidia.rtxremix.minecraft.terrain.SkippedSectionRebuilds;
import com.nvidia.rtxremix.minecraft.profiling.ProfileScope;
import com.nvidia.rtxremix.minecraft.MinecraftRuntime;
import com.nvidia.rtxremix.minecraft.terrain.visibility.ChunkStorageTorus;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.ChunkRenderDispatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 在原版视距范围内查找坐标对应的区段槽位。 */
@Mixin(ViewArea.class)
public abstract class BuiltChunkStorageMixin
        implements ChunkStorageTorus.StorageAccess, BuiltChunkStorageSectionAccess {
    @Shadow
    protected int chunkGridSizeX;

    @Shadow
    protected int chunkGridSizeY;

    @Shadow
    protected int chunkGridSizeZ;

    @Shadow
    @Final
    protected Level level;

    @Shadow
    public ChunkRenderDispatcher.RenderChunk[] chunks;

    private ChunkStorageTorus.Workspace rtxremix$torusWorkspace;

    @Inject(method = "repositionCamera(DD)V", at = @At("HEAD"), cancellable = true)
    private void rtxremix$updateCameraPosition(double cameraX, double cameraZ, CallbackInfo ci) {
        if (!MinecraftRuntime.isRtxEnabled()) {
            return;
        }
        if (rtxremix$torusWorkspace == null) {
            rtxremix$torusWorkspace = new ChunkStorageTorus.Workspace();
        }

        try (ProfileScope scope = ProfileScope.begin("ChunkStorage.updateCameraPosition")) {
            int movedSlots = ChunkStorageTorus.reposition(
                    this,
                    rtxremix$torusWorkspace,
                    chunkGridSizeX,
                    chunkGridSizeY,
                    chunkGridSizeZ,
                    level.getMinBuildHeight(),
                    cameraX,
                    cameraZ);
            scope.captureCount(movedSlots).scannedChunkCount(chunkGridSizeX + chunkGridSizeZ);
        }
        ci.cancel();
    }

    @Override
    public int rtxremix$getOriginX(int slotIndex) {
        return chunks[slotIndex].getOrigin().getX();
    }

    @Override
    public int rtxremix$getOriginZ(int slotIndex) {
        return chunks[slotIndex].getOrigin().getZ();
    }

    @Override
    public void rtxremix$setOrigin(int slotIndex, int x, int y, int z) {
        chunks[slotIndex].setOrigin(x, y, z);
    }

    private ChunkRenderDispatcher.RenderChunk rtxremix$residentSlot(int cx, int sy, int cz) {
        int slotX = Math.floorMod(cx, chunkGridSizeX);
        int slotY = Math.floorMod(sy - level.getMinSection(), chunkGridSizeY);
        int slotZ = Math.floorMod(cz, chunkGridSizeZ);
        ChunkRenderDispatcher.RenderChunk slot = chunks[ChunkStorageTorus.index(slotX, slotY, slotZ, chunkGridSizeX, chunkGridSizeY)];
        BlockPos origin = slot.getOrigin();
        boolean resident = SectionPos.blockToSectionCoord(origin.getX()) == cx
                && SectionPos.blockToSectionCoord(origin.getY()) == sy
                && SectionPos.blockToSectionCoord(origin.getZ()) == cz;
        return resident ? slot : null;
    }

    @Override
    public void rtxremix$scheduleRebuildIfResident(int cx, int sy, int cz) {
        ChunkRenderDispatcher.RenderChunk slot = rtxremix$residentSlot(cx, sy, cz);
        if (slot != null) {
            slot.setDirty(false);
        }
    }

    @Override
    public void rtxremix$flagLoadedSection(int cx, int sy, int cz) {
        if (!NeighbourReflagFilter.sectionInRange(sy, level.getMinSection(), chunkGridSizeY)) {
            return;
        }
        rtxremix$scheduleRebuildIfResident(cx, sy, cz);
        for (int k = 0; k < NeighbourReflagFilter.NEIGHBOUR_COUNT; k++) {
            ChunkRenderDispatcher.RenderChunk slot = rtxremix$residentSlot(
                    cx + NeighbourReflagFilter.DX[k], sy, cz + NeighbourReflagFilter.DZ[k]);
            boolean resident = slot != null;
            boolean awaitingBuild = resident && slot.isDirty();
            int snapshotMask = resident ? ((BuiltChunkNeighbourhoodAccess) slot).rtxremix$snapshotMask() : 0;
            int loaderBit = NeighbourReflagFilter.bit(NeighbourReflagFilter.mirroredIndex(k));
            switch (NeighbourReflagFilter.decideNeighbour(resident, awaitingBuild, snapshotMask, loaderBit)) {
                case FLAG -> {
                    slot.setDirty(false);
                    NeighbourReflagFilter.recordKept();
                }
                case DROP_IN_SNAPSHOT -> SkippedSectionRebuilds.recordNeighbourInSnapshot();
                case SKIP_NOT_RESIDENT, SKIP_AWAITING_BUILD -> {
                }
            }
        }
    }

    @Override
    public void rtxremix$clearNeighbourSnapshotBits(int cx, int cz) {
        int bottomSection = level.getMinSection();
        for (int k = 0; k < NeighbourReflagFilter.NEIGHBOUR_COUNT; k++) {
            int bit = NeighbourReflagFilter.bit(NeighbourReflagFilter.mirroredIndex(k));
            int neighbourX = cx + NeighbourReflagFilter.DX[k];
            int neighbourZ = cz + NeighbourReflagFilter.DZ[k];
            for (int row = 0; row < chunkGridSizeY; row++) {
                ChunkRenderDispatcher.RenderChunk slot = rtxremix$residentSlot(neighbourX, bottomSection + row, neighbourZ);
                if (slot != null) {
                    ((BuiltChunkNeighbourhoodAccess) slot).rtxremix$clearSnapshotBit(bit);
                }
            }
        }
    }
}
