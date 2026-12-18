/*
 * SPDX-FileCopyrightText: Copyright (c) 2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.particle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import net.minecraft.client.particle.SingleQuadParticle.Layer;
import org.junit.jupiter.api.Test;

final class ParticleCapture26Test {
    @Test
    void separateQuadsOfOneParticleKeepTheirIdentitiesEvenAcrossLayers() {
        ParticleOwners owners = new ParticleOwners();
        ParticleOwners.Slot head = new ParticleOwners.Slot(false, true);
        owners.enter(head);
        owners.record(Layer.OPAQUE);
        owners.record(Layer.TRANSLUCENT);
        owners.record(Layer.OPAQUE);
        owners.enter(null);
        owners.record(Layer.OPAQUE);
        assertSame(head, owners.slots(Layer.OPAQUE).get(0));
        var side = owners.slots(Layer.TRANSLUCENT).getFirst();
        assertNotSame(head, side);
        assertTrue(side.feedback);
        assertSame(side.next(), owners.slots(Layer.OPAQUE).get(1));
        assertNull(owners.slots(Layer.OPAQUE).get(2));

        owners.clear();
        assertTrue(owners.slots(Layer.TRANSLUCENT).isEmpty());
        owners.enter(head);
        owners.record(Layer.OPAQUE);
        owners.record(Layer.TRANSLUCENT);
        assertSame(side, owners.slots(Layer.TRANSLUCENT).getFirst());
    }

    @Test
    void smokePreservesTransparencyAndOtherParticlesKeepTheirNativeTint() {
        assertEquals(0x630a0a0a, ParticleCapture26.tint(0x63ffffff, true));
        assertEquals(0x7f3355ee, ParticleCapture26.tint(0x7f3355ee, false));
    }
}
