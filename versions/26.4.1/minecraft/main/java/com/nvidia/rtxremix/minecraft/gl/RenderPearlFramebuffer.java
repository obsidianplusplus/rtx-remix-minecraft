/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.gl;

import com.mojang.renderpearl.api.textures.GpuTexture;
import com.nvidia.rtxremix.minecraft.mixin.GraphicsGlTextureAccessor;
import org.lwjgl.system.MemoryStack;

import static org.lwjgl.opengl.GL45C.*;

/**
 * RenderPearl 只公开颜色纹理，内部帧缓冲由其缓存管理。这里另建一个只含颜色的帧缓冲，
 * 与原版共享同一张图。先覆盖世界，原版随后正常绘制界面，最终从同一张图复制完整画面。
 * 此类不拥有游戏纹理，也不改写其深度、采样参数和原版帧缓冲的附件。
 */
final class RenderPearlFramebuffer implements AutoCloseable {
    // Remix 纹理的第一行对应屏幕顶部，OpenGL 帧缓冲的第一行位于底部。
    static final String VERTEX_SHADER = """
            #version 330 core
            out vec2 uv;
            void main() {
                vec2 corner = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
                gl_Position = vec4(corner * 2.0 - 1.0, 0.0, 1.0);
                uv = vec2(corner.x, 1.0 - corner.y);
            }
            """;
    // 运行时还在编译着色器时，共享图像中可能只有上帧留下的透明像素，此时保留原版世界。
    static final String FRAGMENT_SHADER = """
            #version 330 core
            in vec2 uv;
            uniform sampler2D sourceImage;
            layout(location = 0) out vec4 outputColor;
            void main() {
                vec4 color = texture(sourceImage, uv);
                if (color.a == 0.0) discard;
                outputColor = color;
            }
            """;

    private int framebuffer;
    private int vertexArray;
    private int program;
    private GpuTexture target;
    private int width;
    private int height;

    void initialize(GpuTexture texture) {
        framebuffer = glCreateFramebuffers();
        vertexArray = glCreateVertexArrays();
        if (framebuffer == 0 || vertexArray == 0) {
            throw new IllegalStateException("无法创建 OpenGL 合成帧缓冲或顶点数组");
        }
        attach(texture);
        program = glCreateProgram();
        attachShader(GL_VERTEX_SHADER, VERTEX_SHADER);
        attachShader(GL_FRAGMENT_SHADER, FRAGMENT_SHADER);
        glLinkProgram(program);
        if (glGetProgrami(program, GL_LINK_STATUS) != GL_TRUE) {
            throw new IllegalStateException("无法链接画面合成程序：" + glGetProgramInfoLog(program));
        }
        glProgramUniform1i(program, glGetUniformLocation(program, "sourceImage"), 0);
    }

    private void attachShader(int type, String source) {
        int shader = glCreateShader(type);
        try {
            glShaderSource(shader, source);
            glCompileShader(shader);
            if (glGetShaderi(shader, GL_COMPILE_STATUS) != GL_TRUE) {
                throw new IllegalStateException("无法编译画面合成着色器：" + glGetShaderInfoLog(shader));
            }
            glAttachShader(program, shader);
        } finally {
            glDeleteShader(shader);
        }
    }

    /** 游戏改变分辨率后会更换纹理对象，同一数值的 OpenGL 纹理名也可能被重复使用。 */
    void attach(GpuTexture texture) {
        if (!(texture instanceof GraphicsGlTextureAccessor gl) || texture.isClosed()) {
            throw new IllegalStateException("无法获取 RenderPearl 的 OpenGL 主颜色纹理");
        }
        if (target == texture) return;
        int id = gl.rtxremix$textureId();
        int w = texture.getWidth(0);
        int h = texture.getHeight(0);
        if (id == 0 || w <= 0 || h <= 0 || !glIsTexture(id)) {
            throw new IllegalStateException("游戏主颜色纹理无效");
        }
        target = null;
        glNamedFramebufferTexture(framebuffer, GL_COLOR_ATTACHMENT0, id, 0);
        if (glCheckNamedFramebufferStatus(framebuffer, GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
            throw new IllegalStateException("游戏主颜色帧缓冲区不完整");
        }
        width = w;
        height = h;
        target = texture;
    }

    void copyTo(GlInterop interop) {
        interop.copyFromFramebuffer(framebuffer, width, height);
    }

    /** 原版内部缓存 OpenGL 状态。保存并原样恢复所有临时修改的状态，避免影响后续界面绘制。 */
    void draw(int texture) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var viewport = stack.mallocInt(4);
            var polygon = stack.mallocInt(2);
            var mask = stack.malloc(4);
            glGetIntegerv(GL_VIEWPORT, viewport);
            glGetIntegerv(GL_POLYGON_MODE, polygon);
            glGetBooleani_v(GL_COLOR_WRITEMASK, 0, mask);
            int previousFramebuffer = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
            int previousProgram = glGetInteger(GL_CURRENT_PROGRAM);
            int previousVao = glGetInteger(GL_VERTEX_ARRAY_BINDING);
            int activeTexture = glGetInteger(GL_ACTIVE_TEXTURE);
            int sampler = glGetIntegeri(GL_SAMPLER_BINDING, 0);
            boolean scissor = glIsEnabledi(GL_SCISSOR_TEST, 0);
            boolean blend = glIsEnabledi(GL_BLEND, 0);
            boolean depth = glIsEnabled(GL_DEPTH_TEST);
            boolean stencil = glIsEnabled(GL_STENCIL_TEST);
            boolean cull = glIsEnabled(GL_CULL_FACE);
            glActiveTexture(GL_TEXTURE0);
            int previousTexture = glGetInteger(GL_TEXTURE_BINDING_2D);
            try {
                glBindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer);
                glViewport(0, 0, width, height);
                if (scissor) glDisablei(GL_SCISSOR_TEST, 0);
                if (blend) glDisablei(GL_BLEND, 0);
                if (depth) glDisable(GL_DEPTH_TEST);
                if (stencil) glDisable(GL_STENCIL_TEST);
                if (cull) glDisable(GL_CULL_FACE);
                if (polygon.get(0) != GL_FILL) glPolygonMode(GL_FRONT_AND_BACK, GL_FILL);
                glColorMaski(0, true, true, true, true);
                glUseProgram(program);
                glBindVertexArray(vertexArray);
                glBindSampler(0, 0);
                glBindTexture(GL_TEXTURE_2D, texture);
                glDrawArrays(GL_TRIANGLES, 0, 3);
            } finally {
                glBindTexture(GL_TEXTURE_2D, previousTexture);
                glBindSampler(0, sampler);
                glActiveTexture(activeTexture);
                glBindVertexArray(previousVao);
                glUseProgram(previousProgram);
                glColorMaski(0, mask.get(0) != 0, mask.get(1) != 0, mask.get(2) != 0, mask.get(3) != 0);
                if (polygon.get(0) != GL_FILL) glPolygonMode(GL_FRONT_AND_BACK, polygon.get(0));
                if (cull) glEnable(GL_CULL_FACE);
                if (stencil) glEnable(GL_STENCIL_TEST);
                if (depth) glEnable(GL_DEPTH_TEST);
                if (blend) glEnablei(GL_BLEND, 0);
                if (scissor) glEnablei(GL_SCISSOR_TEST, 0);
                glViewport(viewport.get(0), viewport.get(1), viewport.get(2), viewport.get(3));
                glBindFramebuffer(GL_DRAW_FRAMEBUFFER, previousFramebuffer);
            }
        }
    }

    @Override
    public void close() {
        if (program != 0) glDeleteProgram(program);
        if (vertexArray != 0) glDeleteVertexArrays(vertexArray);
        if (framebuffer != 0) glDeleteFramebuffers(framebuffer);
        target = null;
        program = vertexArray = framebuffer = 0;
    }
}
