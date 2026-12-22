package io.github.clonnix.terrasketch.core.ui;

import java.awt.geom.Arc2D;
import java.awt.geom.Path2D;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Line icons on a grid of 24 by 24, mostly from Lucide. */
enum Icons {
    MOUNTAIN("M9.895 2.553a1 1 0 0 0-1.777-.021l-.061.135-6 17A1 1 0 0 0 3 21h18a1 1 0 0 0 .942-1.336l-5-14a1 1 0 0 0-1.717-.296l-1.208 1.993a1 1 0 0 1-1.752-.067z"),
    HILLS("M2 19c3-8 7-8 9-2 2-9 8-9 11 2"),
    RIVER("M2 12c1.7 1.3 3.300 1.300 5 0s3.300-1.300 5 0 3.300 1.300 5 0 3.300-1.300 5 0M2 19c1.700 1.300 3.300 1.300 5 0s3.300-1.300 5 0 3.300 1.300 5 0 3.300-1.300 5 0M2 5c1.700 1.300 3.300 1.300 5 0s3.300-1.300 5 0 3.300 1.300 5 0 3.300-1.300 5 0"),
    CANYON("M2 5h6l1 6 1 8h4l1-8 1-6h6"),
    SEA("M7 16.300c2.200 0 4-1.830 4-4.050 0-1.160-.570-2.260-1.710-3.190S7.290 6.750 7 5.300c-.290 1.450-1.140 2.840-2.290 3.760S3 11.100 3 12.250c0 2.220 1.800 4.050 4 4.050M12.560 6.600A11 11 0 0 0 14 3.020c.5 2.500 2 4.900 4 6.500s3 3.500 3 5.500a6.980 6.980 0 0 1-11.910 4.970"),
    LAND("M3 9l9-5 9 5-9 5zM3 9v5l9 5 9-5V9"),
    BIOME("M10 10v.200A3 3 0 0 1 8.900 16H5a3 3 0 0 1-1-5.800V10a3 3 0 0 1 6 0M7 16v6M13 19v3M12 19h8.300a1 1 0 0 0 .700-1.700L18 14h.300a1 1 0 0 0 .700-1.700L16 9h.200a1 1 0 0 0 .800-1.700L13 3l-1.400 1.500"),
    STRUCTURE("M10 5V3M14 5V3M15 21v-3a3 3 0 0 0-6 0v3M18 3v8M18 5H6M22 11H2M22 9v10a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V9M6 3v8"),
    SELECT("M13.970 15.760a3 3 0 0 1 1.800-1.800l5.710-2.080a1 1 0 0 0-.100-1.800l-17-7a1 1 0 0 0-1.300 1.300l7 17a1 1 0 0 0 1.860-.040z"),
    UNDO("M9 14L4 9l5-5M4 9h10.500a5.500 5.500 0 0 1 0 11H11"),
    REDO("M15 14l5-5-5-5M20 9H9.500a5.500 5.500 0 0 0 0 11H13"),
    SEARCH("M21 21l-4.340-4.340M19 11a8 8 0 0 1-16 0 8 8 0 0 1 16 0"),
    DOWN("M6 9l6 6 6-6"),
    LEFT("M15 6l-6 6 6 6"),
    RIGHT("M9 6l6 6-6 6"),
    BACK("M12 19l-7-7 7-7M19 12H5"),
    COPY("M10 8h10a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H10a2 2 0 0 1-2-2V10a2 2 0 0 1 2-2M4 16c-1.100 0-2-.900-2-2V4c0-1.100.900-2 2-2h10c1.100 0 2 .900 2 2"),
    TRASH("M10 11v6M14 11v6M19 6v14a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V6M3 6h18M8 6V4a2 2 0 0 1 2-2h4a2 2 0 0 1 2 2v2"),
    CHECK("M20 6L9 17l-5-5"),
    CROSS("M18 6L6 18M6 6l12 12");

    private final Path2D path;

    Icons(String data) {
        this.path = parse(data);
    }

    Path2D path() {
        return this.path;
    }

    /** Reads the part of the SVG path language that the icons use. */
    private static Path2D parse(String data) {
        List<String> parts = new ArrayList<>();
        Matcher matcher = Pattern.compile("[a-zA-Z]|-?(?:\\d+\\.\\d*|\\.\\d+|\\d+)").matcher(data);

        while (matcher.find()) {
            parts.add(matcher.group());
        }

        Path2D path = new Path2D.Double();
        double x = 0.0;
        double y = 0.0;
        double controlX = 0.0;
        double controlY = 0.0;
        double startX = 0.0;
        double startY = 0.0;
        char command = 'M';
        int i = 0;

        while (i < parts.size()) {
            if (Character.isLetter(parts.get(i).charAt(0))) {
                command = parts.get(i++).charAt(0);
            }

            boolean relative = Character.isLowerCase(command);
            char type = Character.toUpperCase(command);
            int count = switch (type) {
                case 'M', 'L' -> 2;
                case 'H', 'V' -> 1;
                case 'C' -> 6;
                case 'S' -> 4;
                case 'A' -> 7;
                default -> 0;
            };
            double[] v = new double[count];

            for (int j = 0; j < count; j++) {
                v[j] = Double.parseDouble(parts.get(i++));
            }

            double baseX = relative ? x : 0.0;
            double baseY = relative ? y : 0.0;
            double nextControlX = Double.NaN;
            double nextControlY = Double.NaN;

            switch (type) {
                case 'M' -> {
                    x = startX = baseX + v[0];
                    y = startY = baseY + v[1];
                    path.moveTo(x, y);
                    command = relative ? 'l' : 'L';
                }
                case 'L' -> path.lineTo(x = baseX + v[0], y = baseY + v[1]);
                case 'H' -> path.lineTo(x = baseX + v[0], y);
                case 'V' -> path.lineTo(x, y = baseY + v[0]);
                case 'C' -> {
                    nextControlX = baseX + v[2];
                    nextControlY = baseY + v[3];
                    path.curveTo(baseX + v[0], baseY + v[1], nextControlX, nextControlY, x = baseX + v[4], y = baseY + v[5]);
                }
                case 'S' -> {
                    nextControlX = baseX + v[0];
                    nextControlY = baseY + v[1];
                    path.curveTo(2.0 * x - controlX, 2.0 * y - controlY, nextControlX, nextControlY, x = baseX + v[2], y = baseY + v[3]);
                }
                case 'A' -> {
                    arc(path, x, y, v[0], v[3] != 0.0, v[4] != 0.0, baseX + v[5], baseY + v[6]);
                    x = baseX + v[5];
                    y = baseY + v[6];
                }
                default -> {
                    path.closePath();
                    x = startX;
                    y = startY;
                }
            }

            controlX = Double.isNaN(nextControlX) ? x : nextControlX;
            controlY = Double.isNaN(nextControlY) ? y : nextControlY;
        }

        return path;
    }

    /** A part of a circle between two places. */
    private static void arc(Path2D path, double x, double y, double radius, boolean large, boolean clockwise, double toX, double toY) {
        double dx = (toX - x) / 2.0;
        double dy = (toY - y) / 2.0;
        double half = Math.hypot(dx, dy);
        double r = Math.max(radius, half);
        double away = Math.sqrt(Math.max(0.0, r * r - half * half)) * (large == clockwise ? 1.0 : -1.0);
        double centerX = x + dx + (half == 0.0 ? 0.0 : dy / half * away);
        double centerY = y + dy - (half == 0.0 ? 0.0 : dx / half * away);
        double from = Math.toDegrees(Math.atan2(-(y - centerY), x - centerX));
        double turn = Math.toDegrees(Math.atan2(-(toY - centerY), toX - centerX)) - from;

        if (clockwise && turn > 0.0) {
            turn -= 360.0;
        } else if (!clockwise && turn < 0.0) {
            turn += 360.0;
        }

        path.append(new Arc2D.Double(centerX - r, centerY - r, r * 2.0, r * 2.0, from, turn, Arc2D.OPEN), true);
    }
}
