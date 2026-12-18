/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.gl;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.ProjectionType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.CoreShaders;
import org.joml.Matrix4f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 将 Remix 输出作为全屏四边形绘制到游戏主帧缓冲区。 */
public class TextureOverlay {

    private static final Logger LOGGER = LoggerFactory.getLogger(TextureOverlay.class);

    private final Minecraft client;

    public TextureOverlay() {
        this.client = Minecraft.getInstance();
        LOGGER.info("TextureOverlay initialized");
    }

    /** 覆盖当前帧缓冲区，使用指定的 GL 纹理。 */
    public void render(int textureId) {
        if (textureId <= 0) {
            return;
        }

        if (client == null || client.getWindow() == null) {
            return;
        }

        try {
            renderTextureOverlay(textureId);
        } catch (Exception e) {
            LOGGER.error("Error rendering texture overlay", e);
        }
    }

    private void renderTextureOverlay(int texId) {
        int width = client.getWindow().getGuiScaledWidth();
        int height = client.getWindow().getGuiScaledHeight();

        if (client.getMainRenderTarget() != null) {
            client.getMainRenderTarget().bindWrite(true);
        }

        ProjectionType savedProjectionType = RenderSystem.getProjectionType();
        Matrix4f savedProjection = RenderSystem.getProjectionMatrix();

        // 关闭混合和深度测试，直接覆盖原版画面。
        RenderSystem.disableDepthTest();
        RenderSystem.depthMask(false);
        RenderSystem.disableBlend();

        Matrix4f projMatrix = new Matrix4f().setOrtho(
            0.0f, (float) width, (float) height, 0.0f, -1000.0f, 1000.0f
        );
        RenderSystem.setProjectionMatrix(projMatrix, ProjectionType.ORTHOGRAPHIC);

        RenderSystem.getModelViewStack().pushMatrix();
        RenderSystem.getModelViewStack().identity();

        // 利用位置纹理着色器丢弃透明度为零的像素，跳过尚未写入的新帧。
        RenderSystem.setShader(CoreShaders.POSITION_TEX);
        RenderSystem.setShaderTexture(0, texId);
        RenderSystem.setShaderColor(1.0f, 1.0f, 1.0f, 1.0f);

        // 跨接口复制已修正图像方向，使用左上角为原点的纹理坐标。
        Matrix4f identity = new Matrix4f();
        BufferBuilder bufferBuilder = Tesselator.getInstance()
            .begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX);

        bufferBuilder.addVertex(identity, 0,     0,      0).setUv(0.0f, 0.0f);
        bufferBuilder.addVertex(identity, 0,     height, 0).setUv(0.0f, 1.0f);
        bufferBuilder.addVertex(identity, width, height, 0).setUv(1.0f, 1.0f);
        bufferBuilder.addVertex(identity, width, 0,      0).setUv(1.0f, 0.0f);

        BufferUploader.drawWithShader(bufferBuilder.buildOrThrow());

        RenderSystem.getModelViewStack().popMatrix();
        RenderSystem.setProjectionMatrix(savedProjection, savedProjectionType);

        RenderSystem.depthMask(true);
        RenderSystem.enableDepthTest();
        // 保留禁用混合状态，界面绘制会按需启用。
        RenderSystem.setShaderColor(1.0f, 1.0f, 1.0f, 1.0f);
    }

    /** 清理渲染资源。 */
    public void shutdown() {
        LOGGER.info("TextureOverlay shutdown");
    }
}
