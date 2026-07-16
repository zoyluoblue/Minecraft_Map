package com.zoyluo.minecraftmap.waypoint;

import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure, bounded parser for complete user-entered XYZ coordinates. */
public final class CoordinateParser {
    public static final int MAX_INPUT_LENGTH = 256;

    private static final String DECIMAL = "([+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+))";
    private static final String SEPARATOR = "(?:\\s*,\\s*|\\s+)";
    private static final Pattern COMPLETE_XYZ = Pattern.compile(
            "\\A\\s*" + DECIMAL + SEPARATOR + DECIMAL + SEPARATOR + DECIMAL + "\\s*\\z"
    );

    private CoordinateParser() {
    }

    public static Coordinates parse(String input) {
        Objects.requireNonNull(input, "input");
        if (input.isEmpty() || input.length() > MAX_INPUT_LENGTH) {
            throw new IllegalArgumentException("Coordinate input length is outside the supported range");
        }
        Matcher matcher = COMPLETE_XYZ.matcher(input);
        if (!matcher.matches()) {
            throw new IllegalArgumentException("Coordinates must contain exactly three decimal XYZ values");
        }
        try {
            return new Coordinates(
                    Double.parseDouble(matcher.group(1)),
                    Double.parseDouble(matcher.group(2)),
                    Double.parseDouble(matcher.group(3))
            );
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("Coordinates contain an invalid decimal value", exception);
        }
    }

    public record Coordinates(double x, double y, double z) {
        public Coordinates {
            x = WaypointValidation.requireCoordinate(x, "x");
            y = WaypointValidation.requireCoordinate(y, "y");
            z = WaypointValidation.requireCoordinate(z, "z");
        }
    }
}
