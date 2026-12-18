/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import com.nvidia.rtxremix.HardcodedVertex;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.UvMapping;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.world.entity.player.Player;
import org.joml.Vector3fc;

import java.util.Arrays;

/**
 * 标准模型只保留烘焙面数组、精灵、染色和支点。命中共享网格时无须展开顶点。
 * 物品四边形则保留逐顶点颜色和图集边界，在同一支点下连续合并。
 */
final class CapturedLayer26 implements CapturedEntityLayer, CapturedEntityGeometry {
    private static final int[] EMPTY = new int[0];
    private static final float[] EMPTY_FLOAT = new float[0];
    private static final long FNV_OFFSET = 0xcbf29ce484222325L;
    private static final long FNV_PRIME = 0x100000001b3L;

    EntityTextureKey texture;
    EntitySurfaceMode mode;
    int index;
    private int parts;
    private Object[] sides = new Object[8];
    private UvMapping[] mapping = new UvMapping[8];
    private int[] bones = new int[8], tints = new int[8], starts = new int[8], counts = new int[8];
    private int[] itemLayer = new int[8];
    private long[] hashes = new long[8];
    private int vertices;
    private float[] x = EMPTY_FLOAT, y = EMPTY_FLOAT, z = EMPTY_FLOAT;
    private float[] nx = EMPTY_FLOAT, ny = EMPTY_FLOAT, nz = EMPTY_FLOAT;
    private float[] u = EMPTY_FLOAT, v = EMPTY_FLOAT;
    private int[] argb = EMPTY, lower = EMPTY, upper = EMPTY;

    @Override public EntityTextureKey textureId() { return texture; }
    @Override public EntitySurfaceMode surfaceMode() { return mode; }
    @Override public CapturedEntityGeometry geometry() { return this; }
    @Override public int layerIndex() { return index; }
    @Override public EntityTopology topology() { return EntityTopology.QUADS; }
    @Override public boolean transientGeometry() { return false; }
    @Override public boolean isVanillaPlayerSkinLayer(Object owner) {
        return owner instanceof Player && !texture.path().startsWith("textures/atlas/");
    }

    @Override public int getPartCount() { return parts; }
    @Override public int getPartStart(int part) { return starts[part]; }
    @Override public int getPartVertexCount(int part) { return counts[part]; }
    @Override public int getPartBone(int part) { return bones[part]; }
    @Override public long getPartHash(int part) { return hashes[part]; }
    @Override public Object getPartSides(int part) { return sides[part]; }
    @Override public Object getPartSprite(int part) { return mapping[part]; }
    @Override public int getPartTint(int part) { return tints[part]; }
    @Override public int getPartBlockItemLayer(int part) { return itemLayer[part]; }
    @Override public boolean isPartDoused(int part) { return false; }
    @Override public int cardFaceOfPartStartingAt(int start) { return -1; }
    @Override public int getVertexCount() { return vertices; }
    @Override public float[] getPx() { return x; }
    @Override public float[] getPy() { return y; }
    @Override public float[] getPz() { return z; }
    @Override public float[] getNx() { return nx; }
    @Override public float[] getNy() { return ny; }
    @Override public float[] getNz() { return nz; }
    @Override public float[] getTu() { return u; }
    @Override public float[] getTv() { return v; }
    @Override public int[] getColors() { return argb; }
    @Override public int[] getTexcoordBoundsMin() { return lower; }
    @Override public int[] getTexcoordBoundsMax() { return upper; }
    @Override public void finishOpenVertex() {}

    @Override
    public void clear() {
        Arrays.fill(sides, 0, parts, null);
        Arrays.fill(mapping, 0, parts, null);
        parts = vertices = 0;
        texture = null;
    }

    private int part(int bone, int color, int layer) {
        if (parts == sides.length) {
            int n = parts * 2;
            sides = Arrays.copyOf(sides, n);
            mapping = Arrays.copyOf(mapping, n);
            bones = Arrays.copyOf(bones, n);
            tints = Arrays.copyOf(tints, n);
            starts = Arrays.copyOf(starts, n);
            counts = Arrays.copyOf(counts, n);
            itemLayer = Arrays.copyOf(itemLayer, n);
            hashes = Arrays.copyOf(hashes, n);
        }
        int part = parts++;
        bones[part] = bone;
        tints[part] = color;
        itemLayer[part] = layer;
        starts[part] = vertices;
        counts[part] = 0;
        hashes[part] = FNV_OFFSET;
        return part;
    }

    void cube(ModelPart.Polygon[] faces, UvMapping sprite, int bone, int color) {
        int part = part(bone, color, EntityRenderContext.NO_BLOCK_ITEM);
        sides[part] = faces;
        mapping[part] = sprite;
        counts[part] = faces.length * 4;
    }

    void quad(BakedQuad quad, int bone, int color, int layer) {
        int part = parts - 1;
        if (part < 0 || bones[part] != bone || sides[part] != null || itemLayer[part] != layer
                || counts[part] + 4 > MAX_VERTICES) {
            part = part(bone, -1, layer);
        }
        var sprite = quad.materialInfo().sprite();
        var direction = quad.direction();
        int min = HardcodedVertex.packHalf2x16(sprite.getU0(), sprite.getV0());
        int max = HardcodedVertex.packHalf2x16(sprite.getU1(), sprite.getV1());
        long hash = fold(fold(fold(fold(hashes[part], color), min), max), direction.ordinal());
        reserve(4);
        for (int i = 0; i < 4; i++) {
            Vector3fc p = quad.position(i);
            long uv = quad.packedUV(i);
            vertex(p.x(), p.y(), p.z(), direction.getStepX(), direction.getStepY(), direction.getStepZ(),
                    UVPair.unpackU(uv), UVPair.unpackV(uv), color, min, max);
            hash = fold(hash, Float.floatToRawIntBits(p.x()));
            hash = fold(hash, Float.floatToRawIntBits(p.y()));
            hash = fold(hash, Float.floatToRawIntBits(p.z()));
            hash = fold(hash, uv);
        }
        hashes[part] = hash;
        counts[part] += 4;
    }

    private static long fold(long hash, long bits) {
        return (hash ^ bits) * FNV_PRIME;
    }

    @Override
    public void emitCuboid(Object faces, int color, int bone, Object sprite) {
        emitCuboid(faces, color, bone, sprite, 0);
    }

    @Override
    public void emitCuboid(Object faces, int color, int bone, Object sprite, float offset) {
        UvMapping uv = (UvMapping) sprite;
        int min = 0;
        int max = 0;
        if (uv instanceof TextureAtlasSprite tile) {
            min = HardcodedVertex.packHalf2x16(tile.getU0(), tile.getV0());
            max = HardcodedVertex.packHalf2x16(tile.getU1(), tile.getV1());
        }
        ModelPart.Polygon[] polygons = (ModelPart.Polygon[]) faces;
        reserve(polygons.length * 4);
        for (var face : polygons) {
            Vector3fc n = face.normal();
            for (var p : face.vertices()) {
                vertex(p.worldX() + n.x() * offset, p.worldY() + n.y() * offset, p.worldZ() + n.z() * offset,
                        n.x(), n.y(), n.z(), uv == null ? p.u() : uv.getU(p.u()),
                        uv == null ? p.v() : uv.getV(p.v()), color, min, max);
            }
        }
    }

    private void vertex(float px, float py, float pz, float dx, float dy, float dz,
                        float tu, float tv, int color, int min, int max) {
        int i = vertices++;
        x[i] = px;
        y[i] = py;
        z[i] = pz;
        nx[i] = dx;
        ny[i] = dy;
        nz[i] = dz;
        u[i] = tu;
        v[i] = tv;
        argb[i] = color;
        lower[i] = min;
        upper[i] = max;
    }

    private void reserve(int additional) {
        if (vertices + additional <= x.length) return;
        int n = Math.max(Math.max(32, x.length * 2), vertices + additional);
        x = Arrays.copyOf(x, n);
        y = Arrays.copyOf(y, n);
        z = Arrays.copyOf(z, n);
        nx = Arrays.copyOf(nx, n);
        ny = Arrays.copyOf(ny, n);
        nz = Arrays.copyOf(nz, n);
        u = Arrays.copyOf(u, n);
        v = Arrays.copyOf(v, n);
        argb = Arrays.copyOf(argb, n);
        lower = Arrays.copyOf(lower, n);
        upper = Arrays.copyOf(upper, n);
    }
}
