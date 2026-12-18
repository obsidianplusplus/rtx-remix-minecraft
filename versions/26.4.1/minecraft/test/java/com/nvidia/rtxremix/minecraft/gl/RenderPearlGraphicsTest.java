/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.gl;

import com.nvidia.rtxremix.minecraft.gl.MinecraftOpenGlGraphicsIntegration.GraphicsUnavailable;
import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeElement;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.util.List;
import org.junit.jupiter.api.Test;

import static com.nvidia.rtxremix.minecraft.gl.MinecraftOpenGlGraphicsIntegration.requireOpenGl;
import static com.nvidia.rtxremix.minecraft.gl.MinecraftOpenGlGraphicsIntegration.requireWindow;
import static org.junit.jupiter.api.Assertions.*;

/** 读取本版原始类文件核对实际调用顺序，不启动游戏，不创建图形设备。 */
class RenderPearlGraphicsTest {
    @Test
    void rejectsVulkanBeforeTouchingOpenGlAndShowsTheGameArgument() {
        for (String backend : new String[] {"Vulkan", null, "未知后端"}) {
            var error = assertThrows(GraphicsUnavailable.class, () -> requireOpenGl(backend));
            assertTrue(error.getMessage().contains("--graphicsBackend OPENGL"));
            assertTrue(error.getMessage().contains("重启游戏"));
        }
        assertDoesNotThrow(() -> requireOpenGl("OpenGL"));
    }

    @Test
    void rejectsMissingWin32WindowAndCanCloseBeforeAttachment() {
        assertThrows(GraphicsUnavailable.class, () -> requireWindow(0L));
        assertThrows(GraphicsUnavailable.class, () -> requireWindow(-1L));
        assertDoesNotThrow(() -> requireWindow(0x12340000L));
        var graphics = new MinecraftOpenGlGraphicsIntegration();
        graphics.close();
        graphics.close();
        assertEquals(0, graphics.depthTexture());
    }

    @Test
    void worldFinishesBeforeTheGuiAndTheSurfaceCopiesTheCompleteImage() throws IOException {
        var render = code("net/minecraft/client/renderer/GameRenderer", "render");
        assertTrue(call(render, "GameRenderer", "renderLevel") < call(render, "GameRenderer", "applyPostEffects"));
        assertTrue(call(render, "GameRenderer", "applyPostEffects") < call(render, "GuiRenderer", "render"));
        var frame = code("net/minecraft/client/Minecraft", "renderFrame");
        assertTrue(call(frame, "GameRenderer", "render") < call(frame, "GpuSurface", "blitFromTexture"));
        assertTrue(call(frame, "GpuSurface", "blitFromTexture") < call(frame, "GpuSurface", "present"));
    }

    @Test
    void onlyTheBackendSwapCanBeCancelledWithoutLeakingAcquisition() throws IOException {
        var frontend = code("com/mojang/renderpearl/frontend/FrontendGpuSurface", "present");
        int present = call(frontend, "GpuSurfaceBackend", "present");
        assertTrue(frontend.subList(present + 1, frontend.size()).stream().anyMatch(element ->
                element instanceof FieldInstruction field && field.name().equalsString("hasImageAcquired")
                        && field.opcode() == java.lang.classfile.Opcode.PUTFIELD));
        var backend = code("com/mojang/renderpearl/backend/opengl/GlSurface", "present");
        assertEquals(1, backend.stream().filter(InvokeInstruction.class::isInstance).count());
        call(backend, "SDLVideo", "SDL_GL_SwapWindow");
    }

    @Test
    void textureAccessorMatchesTheIdActuallyUsedByRenderPearl() throws IOException {
        var getter = code("com/mojang/renderpearl/backend/opengl/GlTexture", "glId");
        assertTrue(getter.stream().anyMatch(element -> element instanceof FieldInstruction field
                && field.name().equalsString("id") && field.type().equalsString("I")));
        call(code("com/mojang/renderpearl/backend/opengl/GlCommandEncoder", "presentTexture"), "GlTexture", "glId");
    }

    @Test
    void skyAndEntityReadbacksAlwaysIsolateTheWindowPixelLayout() throws IOException {
        String root = "com/nvidia/rtxremix/minecraft/";
        String sky = root + "sky/AtmosphericSkyGenerator";
        call(code(sky, "createTexture"), "GL42", "glTexStorage2D");
        assertIsolatedReadback(code(sky, "enqueueReadback"), "GL11", "glGetTexImage");
        assertIsolatedReadback(code(sky, "readTransmittanceLut"), "GL11", "glGetTexImage");
        assertIsolatedReadback(code(root + "entity/EntityTextures26", "pixels"), "GL45C", "glGetTextureImage");
    }

    private static void assertIsolatedReadback(List<CodeElement> code, String owner, String method) {
        int read = call(code, owner, method);
        assertTrue(call(code, "PixelPackState", "begin") < read);
        assertTrue(call(code, "PixelPackState", "close") > read);
    }

    @Test
    void transparentUnwrittenPixelsKeepTheVanillaWorld() {
        assertTrue(RenderPearlFramebuffer.FRAGMENT_SHADER.contains("if (color.a == 0.0) discard;"));
        assertTrue(RenderPearlFramebuffer.VERTEX_SHADER.contains("1.0 - corner.y"));
    }

    private static List<CodeElement> code(String type, String method) throws IOException {
        try (var stream = RenderPearlGraphicsTest.class.getResourceAsStream("/" + type + ".class")) {
            assertNotNull(stream, type);
            var model = ClassFile.of().parse(stream.readAllBytes());
            return model.methods().stream().filter(m -> m.methodName().equalsString(method))
                    .findFirst().orElseThrow().code().orElseThrow().elementList();
        }
    }

    private static int call(List<CodeElement> code, String owner, String method) {
        for (int i = 0; i < code.size(); i++) {
            if (code.get(i) instanceof InvokeInstruction invoke
                    && invoke.owner().asInternalName().endsWith("/" + owner)
                    && invoke.name().equalsString(method)) return i;
        }
        return fail(owner + "." + method);
    }
}
