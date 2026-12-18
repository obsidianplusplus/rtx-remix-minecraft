/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix;

/**
 * 半透明材质扩展信息，适用于水、玻璃和冰等具有折射和透射性质的材质。
 */
public class MaterialInfoTranslucentEXT {
    public long transmittanceTexture;
    public float refractiveIndex = 1.33f;
    public Float3D transmittanceColor = new Float3D(0.9f, 0.95f, 1.0f);
    public float transmittanceMeasurementDistance = 10.0f;
    public int thinWallThickness_hasvalue = 0;
    public float thinWallThickness_value = 0.001f;
    public int useDiffuseLayer = 0;

    public MaterialInfoTranslucentEXT() {}

    public static class Builder {
        private long transmittanceTexture = 0;
        private float refractiveIndex = 1.33f;
        private Float3D transmittanceColor = new Float3D(0.9f, 0.95f, 1.0f);
        private float transmittanceMeasurementDistance = 10.0f;
        private boolean useThinWall = false;
        private float thinWallThickness = 0.001f;
        private boolean useDiffuseLayer = false;

        /**
         * 设置材质折射率。常用值为空气 1.0、水 1.33、玻璃 1.5、金刚石 2.4。
         */
        public Builder refractiveIndex(float ior) {
            this.refractiveIndex = ior;
            return this;
        }

        /**
         * 设置透射光颜色。各通道越接近 1.0 越清澈，数值较低时着色更明显。
         */
        public Builder transmittanceColor(float r, float g, float b) {
            this.transmittanceColor = new Float3D(r, g, b);
            return this;
        }

        /**
         * 设置测量透射光颜色时的传输距离。距离越短，介质越浓稠或浑浊。
         */
        public Builder transmittanceMeasurementDistance(float meters) {
            this.transmittanceMeasurementDistance = meters;
            return this;
        }

        public Builder transmittanceTexture(long textureHandle) {
            this.transmittanceTexture = textureHandle;
            return this;
        }

        /**
         * 为玻璃板等薄型半透明表面启用薄壁模式。
         * @param thickness 以世界单位计量的厚度
         */
        public Builder thinWall(float thickness) {
            this.useThinWall = true;
            this.thinWallThickness = thickness;
            return this;
        }

        /**
         * 在半透明材质上启用漫反射层。启用后，反照率纹理用作漫反射覆盖层。
         */
        public Builder useDiffuseLayer(boolean enable) {
            this.useDiffuseLayer = enable;
            return this;
        }

        public MaterialInfoTranslucentEXT build() {
            MaterialInfoTranslucentEXT ext = new MaterialInfoTranslucentEXT();
            ext.transmittanceTexture = this.transmittanceTexture;
            ext.refractiveIndex = this.refractiveIndex;
            ext.transmittanceColor = this.transmittanceColor;
            ext.transmittanceMeasurementDistance = this.transmittanceMeasurementDistance;
            ext.thinWallThickness_hasvalue = this.useThinWall ? 1 : 0;
            ext.thinWallThickness_value = this.thinWallThickness;
            ext.useDiffuseLayer = this.useDiffuseLayer ? 1 : 0;
            return ext;
        }
    }

    public static Builder builder() {
        return new Builder();
    }
}
