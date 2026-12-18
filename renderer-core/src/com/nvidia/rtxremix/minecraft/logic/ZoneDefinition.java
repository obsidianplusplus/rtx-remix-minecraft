/*
 * SPDX-FileCopyrightText: Copyright (c) 2024-2026 NVIDIA CORPORATION & AFFILIATES. All rights reserved.
 * SPDX-License-Identifier: Apache-2.0
 */
package com.nvidia.rtxremix.minecraft.logic;

import java.util.Locale;
import java.util.Objects;

/**
 * 从玩家输入或命令方块标记解析区域定义。标记只提供文本，不执行命令。
 * <pre>
 * [/]rtx zone define &lt;name&gt;
 *     ([--inner r] [--outer r] [--center x y z] | --box x1 y1 z1 x2 y2 z2 [--fade d])
 *     [--channel mc.zone.&lt;name&gt;]
 * </pre>
 * 默认通道为 ZONE_PREFIX 加区域名。球形区域默认以玩家或方块为中心，内半径 10、外半径 30。
 * 仅指定内半径时外半径取内半径加 20；仅指定外半径时内半径取外半径减 20，下限为 0。
 * 长方体区域使用绝对坐标，默认渐隐距离为 20。补全默认值后校验，拒绝重复参数和非有限数值。
 * 解析和权重计算独立于客户端，方便直接测试。
 */
public final class ZoneDefinition {
    // 默认参数
    /** 同时省略 --inner 和 --outer 时的内半径。 */
    static final double DEFAULT_INNER_RADIUS = 10.0;
    /** 默认渐隐距离，球形取内外半径之差，长方体对应 --fade。 */
    static final double DEFAULT_FADE_BAND = 20.0;

    private final String name;
    private final String channel;
    private final boolean isBox;
    // 球形区域字段
    private final double cx, cy, cz, innerRadius, outerRadius;
    // 长方体区域字段
    private final double minX, minY, minZ, maxX, maxY, maxZ, fade;
    private final boolean usedDefaultRadii;
    private final boolean usedDefaultFade;

    private ZoneDefinition(String name, String channel, boolean isBox,
                           double cx, double cy, double cz, double innerRadius, double outerRadius,
                           double minX, double minY, double minZ, double maxX, double maxY, double maxZ, double fade,
                           boolean usedDefaultRadii, boolean usedDefaultFade) {
        this.name = name;
        this.channel = channel;
        this.isBox = isBox;
        this.cx = cx;
        this.cy = cy;
        this.cz = cz;
        this.innerRadius = innerRadius;
        this.outerRadius = outerRadius;
        this.minX = minX;
        this.minY = minY;
        this.minZ = minZ;
        this.maxX = maxX;
        this.maxY = maxY;
        this.maxZ = maxZ;
        this.fade = fade;
        this.usedDefaultRadii = usedDefaultRadii;
        this.usedDefaultFade = usedDefaultFade;
    }

    public String name() {
        return name;
    }

    public String channel() {
        return channel;
    }

    public boolean isBox() {
        return isBox;
    }

    /** 球心 X 坐标，长方体区域为 0。 */
    public double centerX() {
        return cx;
    }

    /** 球心 Y 坐标，长方体区域为 0。 */
    public double centerY() {
        return cy;
    }

    /** 球心 Z 坐标，长方体区域为 0。 */
    public double centerZ() {
        return cz;
    }

    /** 仅适用于球形区域，长方体区域为 0。 */
    public double innerRadius() {
        return innerRadius;
    }

    /** 仅适用于球形区域，长方体区域为 0。 */
    public double outerRadius() {
        return outerRadius;
    }

    /** 长方体最小 X 坐标，球形区域为 0。 */
    public double minX() {
        return minX;
    }

    /** 长方体最小 Y 坐标，球形区域为 0。 */
    public double minY() {
        return minY;
    }

    /** 长方体最小 Z 坐标，球形区域为 0。 */
    public double minZ() {
        return minZ;
    }

    /** 长方体最大 X 坐标，球形区域为 0。 */
    public double maxX() {
        return maxX;
    }

    /** 长方体最大 Y 坐标，球形区域为 0。 */
    public double maxY() {
        return maxY;
    }

    /** 长方体最大 Z 坐标，球形区域为 0。 */
    public double maxZ() {
        return maxZ;
    }

    /** 仅适用于长方体区域，球形区域为 0。 */
    public double fade() {
        return fade;
    }

    /** 球形区域是否有至少一个半径采用了默认值。 */
    public boolean usedDefaultRadii() {
        return usedDefaultRadii;
    }

    /** 长方体区域是否采用了默认渐隐距离。 */
    public boolean usedDefaultFade() {
        return usedDefaultFade;
    }

    /**
     * 根据存档字段重建规范化的球形区域。包内可见，允许存档编解码器复用解析校验逻辑，
     * 同时避免引入 Minecraft 的 NBT 类型。
     */
    static ZoneDefinition storedSphere(String name, String channel,
                                       double cx, double cy, double cz,
                                       double innerRadius, double outerRadius) {
        return createSphere(name, channel, cx, cy, cz, innerRadius, outerRadius, false);
    }

    /** 根据存档字段重建规范化的长方体区域。 */
    static ZoneDefinition storedBox(String name, String channel,
                                    double minX, double minY, double minZ,
                                    double maxX, double maxY, double maxZ,
                                    double fade) {
        return createBox(name, channel, minX, minY, minZ, maxX, maxY, maxZ, fade, false);
    }

    /** 计算相机位置的空间权重，采用平滑阶跃函数衰减，范围为 [0, 1]。 */
    public float weight(double x, double y, double z) {
        double t;
        if (isBox) {
            double dx = Math.max(Math.max(minX - x, 0.0), x - maxX);
            double dy = Math.max(Math.max(minY - y, 0.0), y - maxY);
            double dz = Math.max(Math.max(minZ - z, 0.0), z - maxZ);
            double outside = Math.sqrt(dx * dx + dy * dy + dz * dz);
            t = 1.0 - Math.min(outside / fade, 1.0);
        } else {
            double dist = Math.sqrt((x - cx) * (x - cx) + (y - cy) * (y - cy) + (z - cz) * (z - cz));
            if (dist <= innerRadius) {
                t = 1.0;
            } else if (dist >= outerRadius) {
                t = 0.0;
            } else {
                t = (outerRadius - dist) / (outerRadius - innerRadius);
            }
        }
        return (float) (t * t * (3.0 - 2.0 * t)); // 平滑阶跃
    }

    public static ZoneDefinition parse(String spec, double defaultX, double defaultY, double defaultZ) {
        String[] tokens = spec.trim().split("\\s+");
        int i = 0;
        if (i < tokens.length && tokens[i].startsWith("/")) {
            tokens[i] = tokens[i].substring(1);
        }
        if (tokens.length < 3 || !tokens[0].equals("rtx") || !tokens[1].equals("zone") || !tokens[2].equals("define")) {
            throw new IllegalArgumentException("请使用 rtx zone define 命令：" + spec);
        }
        if (tokens.length < 4) {
            throw new IllegalArgumentException("缺少区域名");
        }
        String name = tokens[3];
        if (name.startsWith("--")) {
            throw new IllegalArgumentException("缺少区域名");
        }

        double cx = defaultX, cy = defaultY, cz = defaultZ;
        boolean centerSpecified = false;
        Double inner = null, outer = null, fade = null;
        double[] box = null;
        String channel = null;

        i = 4;
        while (i < tokens.length) {
            String flag = tokens[i].toLowerCase(Locale.ROOT);
            switch (flag) {
                case "--center": {
                    rejectDuplicate(centerSpecified, flag);
                    centerSpecified = true;
                    cx = parseDouble(tokens, i + 1, flag);
                    cy = parseDouble(tokens, i + 2, flag);
                    cz = parseDouble(tokens, i + 3, flag);
                    i += 4;
                    break;
                }
                case "--inner": {
                    rejectDuplicate(inner != null, flag);
                    inner = parseDouble(tokens, i + 1, flag);
                    i += 2;
                    break;
                }
                case "--outer": {
                    rejectDuplicate(outer != null, flag);
                    outer = parseDouble(tokens, i + 1, flag);
                    i += 2;
                    break;
                }
                case "--fade": {
                    rejectDuplicate(fade != null, flag);
                    fade = parseDouble(tokens, i + 1, flag);
                    i += 2;
                    break;
                }
                case "--box": {
                    rejectDuplicate(box != null, flag);
                    box = new double[6];
                    for (int k = 0; k < 6; k++) {
                        box[k] = parseDouble(tokens, i + 1 + k, flag);
                    }
                    i += 7;
                    break;
                }
                case "--channel": {
                    rejectDuplicate(channel != null, flag);
                    if (i + 1 >= tokens.length || tokens[i + 1].startsWith("--")) {
                        throw new IllegalArgumentException("请指定 --channel 的值");
                    }
                    channel = tokens[i + 1];
                    i += 2;
                    break;
                }
                default:
                    throw new IllegalArgumentException("未知参数：" + tokens[i]);
            }
        }

        if (channel == null) {
            channel = LogicChannels.ZONE_PREFIX + name;
        }

        if (box != null) {
            if (inner != null || outer != null) {
                throw new IllegalArgumentException("--box 不能与 --inner 或 --outer 一起使用");
            }
            if (centerSpecified) {
                throw new IllegalArgumentException("--box 使用绝对顶点坐标，不能与 --center 一起使用");
            }
            boolean usedDefaultFade = false;
            if (fade == null) {
                fade = DEFAULT_FADE_BAND;
                usedDefaultFade = true;
            }
            return createBox(name, channel,
                    box[0], box[1], box[2], box[3], box[4], box[5], fade, usedDefaultFade);
        }
        if (fade != null) {
            throw new IllegalArgumentException("--fade 仅适用于 --box，球形区域请使用 --inner 和 --outer");
        }
        // 补全可选的内外半径后统一校验。
        boolean usedDefaultRadii = false;
        if (inner == null && outer == null) {
            inner = DEFAULT_INNER_RADIUS;
            outer = DEFAULT_INNER_RADIUS + DEFAULT_FADE_BAND;
            usedDefaultRadii = true;
        } else if (outer == null) {
            outer = inner + DEFAULT_FADE_BAND;
            usedDefaultRadii = true;
        } else if (inner == null) {
            inner = Math.max(0.0, outer - DEFAULT_FADE_BAND);
            usedDefaultRadii = true;
        }
        return createSphere(name, channel, cx, cy, cz, inner, outer, usedDefaultRadii);
    }

    private static ZoneDefinition createSphere(String name, String channel,
                                               double cx, double cy, double cz,
                                               double innerRadius, double outerRadius,
                                               boolean usedDefaultRadii) {
        validateIdentity(name, channel);
        requireFinite("球心坐标和半径", cx, cy, cz, innerRadius, outerRadius);
        if (innerRadius < 0) {
            throw new IllegalArgumentException("--inner 必须大于或等于 0");
        }
        if (innerRadius >= outerRadius) {
            throw new IllegalArgumentException("--inner 必须小于 --outer");
        }
        return new ZoneDefinition(name, channel, false, cx, cy, cz, innerRadius, outerRadius,
                0, 0, 0, 0, 0, 0, 0, usedDefaultRadii, false);
    }

    private static ZoneDefinition createBox(String name, String channel,
                                            double x1, double y1, double z1,
                                            double x2, double y2, double z2,
                                            double fade, boolean usedDefaultFade) {
        validateIdentity(name, channel);
        requireFinite("长方体顶点坐标和渐隐距离", x1, y1, z1, x2, y2, z2, fade);
        if (fade <= 0) {
            throw new IllegalArgumentException("--fade 必须大于 0");
        }
        return new ZoneDefinition(name, channel, true,
                0, 0, 0, 0, 0,
                Math.min(x1, x2), Math.min(y1, y2), Math.min(z1, z2),
                Math.max(x1, x2), Math.max(y1, y2), Math.max(z1, z2), fade,
                false, usedDefaultFade);
    }

    private static void validateIdentity(String name, String channel) {
        if (name == null || name.trim().isEmpty() || name.startsWith("--") || containsWhitespace(name)) {
            throw new IllegalArgumentException("区域名无效");
        }
        if (channel == null || channel.trim().isEmpty() || containsWhitespace(channel)) {
            throw new IllegalArgumentException("区域通道无效");
        }
    }

    private static boolean containsWhitespace(String value) {
        return value.codePoints().anyMatch(Character::isWhitespace);
    }

    private static void requireFinite(String fields, double... values) {
        for (double value : values) {
            if (!Double.isFinite(value)) {
                throw new IllegalArgumentException(fields + "必须为有限数值");
            }
        }
    }

    private static void rejectDuplicate(boolean seen, String flag) {
        if (seen) {
            throw new IllegalArgumentException("重复参数：" + flag);
        }
    }

    private static double parseDouble(String[] tokens, int index, String flag) {
        if (index >= tokens.length) {
            throw new IllegalArgumentException(flag + " 缺少参数值");
        }
        double v;
        try {
            v = Double.parseDouble(tokens[index]);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(flag + " 的值不是数字：" + tokens[index]);
        }
        if (!Double.isFinite(v)) {
            throw new IllegalArgumentException(flag + " 的值不是有限数值：" + tokens[index]);
        }
        return v;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof ZoneDefinition)) {
            return false;
        }
        ZoneDefinition zone = (ZoneDefinition) other;
        return isBox == zone.isBox
                && Double.compare(cx, zone.cx) == 0
                && Double.compare(cy, zone.cy) == 0
                && Double.compare(cz, zone.cz) == 0
                && Double.compare(innerRadius, zone.innerRadius) == 0
                && Double.compare(outerRadius, zone.outerRadius) == 0
                && Double.compare(minX, zone.minX) == 0
                && Double.compare(minY, zone.minY) == 0
                && Double.compare(minZ, zone.minZ) == 0
                && Double.compare(maxX, zone.maxX) == 0
                && Double.compare(maxY, zone.maxY) == 0
                && Double.compare(maxZ, zone.maxZ) == 0
                && Double.compare(fade, zone.fade) == 0
                && name.equals(zone.name)
                && channel.equals(zone.channel);
    }

    @Override
    public int hashCode() {
        return Objects.hash(name, channel, isBox, cx, cy, cz, innerRadius, outerRadius,
                minX, minY, minZ, maxX, maxY, maxZ, fade);
    }
}
