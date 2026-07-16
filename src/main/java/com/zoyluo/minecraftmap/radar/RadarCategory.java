package com.zoyluo.minecraftmap.radar;

public enum RadarCategory {
    SELF(0xFFFFFFFF),
    PLAYER(0xFF4A90FF),
    FRIENDLY(0xFF57C96B),
    NEUTRAL(0xFFF2C94C),
    HOSTILE(0xFFEB5757),
    UNKNOWN(0xFF9BA3AF);

    private final int argb;

    RadarCategory(int argb) {
        this.argb = argb;
    }

    public int argb() {
        return argb;
    }
}
