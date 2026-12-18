/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.entity;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.instruction.InvokeInstruction;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 读取当前加载器实际使用的类，核对延迟批次的所有者、动画和手部捕获的时序。 */
class EntityRenderOrderTest {
    @Test
    void collectsOwnersBeforeRenderingBatches() throws IOException {
        var world = calls("renderer/LevelRenderer", "render");
        assertTrue(position(world, "LevelRenderer.submitFeatures")
                < position(world, "FeatureRenderDispatcher.prepareFrame"));
        var hands = calls("renderer/GameRenderer", "renderItemInHand");
        assertTrue(position(hands, "FirstPersonHandsAndItemsRenderer.submitHandsWithItems")
                < position(hands, "FeatureRenderDispatcher.prepareFrame"));
        position(calls("renderer/SubmitNodeCollection", "submitModel"), "ModelFeatureRenderer$Submit.<init>");
        position(calls("renderer/SubmitNodeCollection", "submitItem"), "ItemFeatureRenderer$Submit.<init>");
    }

    @Test
    void readsAnimatedPivotsAndMainItemPass() throws IOException {
        var model = calls("renderer/feature/ModelFeatureRenderer", "prepareModel");
        assertTrue(position(model, "Model.setupAnim") < position(model, "Model.renderToBuffer"));
        position(calls("model/geom/ModelPart", "compile"), "ModelPart$Cube.compile");
        position(calls("renderer/feature/ItemFeatureRenderer", "prepareSubmit"), "ItemFeatureRenderer.prepareMainSubmit");
    }

    @Test
    void eachBlockEntityOverloadHasOneOwnerArgument() throws IOException {
        var dispatcher = read("renderer/blockentity/BlockEntityRenderDispatcher");
        var overloads = dispatcher.methods().stream().filter(m -> m.methodName().equalsString("tryExtractRenderState"))
                .toList();
        assertFalse(overloads.isEmpty());
        for (var method : overloads) {
            var signature = method.methodTypeSymbol();
            assertEquals(1, signature.parameterList().stream()
                    .filter(t -> t.descriptorString().equals("Lnet/minecraft/world/level/block/entity/BlockEntity;"))
                    .count(), signature::toString);
            assertEquals("Lnet/minecraft/client/renderer/blockentity/state/BlockEntityRenderState;",
                    signature.returnType().descriptorString());
        }
    }

    private static ClassModel read(String type) throws IOException {
        try (var input = EntityRenderOrderTest.class.getResourceAsStream("/net/minecraft/client/" + type + ".class")) {
            assertNotNull(input, type);
            return ClassFile.of().parse(input.readAllBytes());
        }
    }

    private static List<String> calls(String type, String method) throws IOException {
        return read(type).methods().stream().filter(m -> m.methodName().equalsString(method))
                .findFirst().orElseThrow().code().orElseThrow().elementList().stream()
                .filter(InvokeInstruction.class::isInstance).map(InvokeInstruction.class::cast)
                .map(i -> i.owner().asInternalName() + "." + i.name().stringValue()).toList();
    }

    private static int position(List<String> calls, String target) {
        for (int i = 0; i < calls.size(); i++) {
            if (calls.get(i).endsWith("/" + target)) return i;
        }
        return fail(target);
    }
}
