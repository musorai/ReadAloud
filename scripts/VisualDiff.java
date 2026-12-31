// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import javax.imageio.ImageIO;

/** Dependency-free visual comparison for the Discover reference lock. */
public final class VisualDiff {
    private static final double DEFAULT_MAE = 0.035;

    private static final class Result {
        final String name;
        final BufferedImage reference;
        final BufferedImage app;
        final BufferedImage diff;
        final double mae;
        final Double coverMae;
        final int maxHeightDeltaPx;
        double maeLimit;
        boolean sizePass;

        Result(
            String name,
            BufferedImage reference,
            BufferedImage app,
            BufferedImage diff,
            double mae,
            Double coverMae,
            int maxHeightDeltaPx,
            double maeLimit,
            boolean sizePass
        ) {
            this.name = name;
            this.reference = reference;
            this.app = app;
            this.diff = diff;
            this.mae = mae;
            this.coverMae = coverMae;
            this.maxHeightDeltaPx = maxHeightDeltaPx;
            this.maeLimit = maeLimit;
            this.sizePass = sizePass;
        }

        boolean passed() {
            return sizePass && mae <= maeLimit;
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 4 || args.length > 5) {
            System.err.println("Usage: VisualDiff.java <reference-lock> <appVisual> <board-dir> <thresholds.properties> [calibrate]");
            System.exit(2);
        }
        Path referenceRoot = Paths.get(args[0]);
        Path referenceCaptures = Files.isDirectory(referenceRoot.resolve("captures"))
            ? referenceRoot.resolve("captures")
            : referenceRoot;
        Path appDirectory = Paths.get(args[1]);
        Path boardDirectory = Paths.get(args[2]);
        Path thresholdsPath = Paths.get(args[3]);
        boolean calibrate = args.length == 5 && args[4].equals("calibrate");
        Files.createDirectories(boardDirectory);

        Properties thresholds = loadThresholds(thresholdsPath);
        FileList appFiles = new FileList(appDirectory);
        if (appFiles.files.isEmpty()) {
            throw new IOException("No app PNGs found in " + appDirectory);
        }

        List<Result> results = new ArrayList<>();
        for (Path appPath : appFiles.files) {
            String name = appPath.getFileName().toString();
            Path referencePath = referenceCaptures.resolve(name);
            if (!Files.isRegularFile(referencePath)) {
                throw new IOException("No reference PNG for " + name + " at " + referencePath);
            }
            BufferedImage app = readImage(appPath);
            BufferedImage reference = readImage(referencePath);
            String state = name.substring(0, name.length() - 4);
            int heightBudget = heightBudget(thresholds, state);
            boolean sizePass = app.getWidth() == reference.getWidth()
                && Math.abs(app.getHeight() - reference.getHeight()) <= heightBudget;
            BufferedImage diff = new BufferedImage(
                Math.max(reference.getWidth(), app.getWidth()),
                Math.max(reference.getHeight(), app.getHeight()),
                BufferedImage.TYPE_INT_RGB
            );
            double mae = compare(reference, app, diff, null);
            Double coverMae = hasCoverBand(state)
                ? compare(reference, app, null, 0.45)
                : null;
            results.add(new Result(
                state,
                reference,
                app,
                diff,
                mae,
                coverMae,
                heightBudget,
                maeBudget(thresholds, state),
                sizePass
            ));
        }

        if (calibrate) {
            for (Result result : results) {
                if (result.mae > 0.12) {
                    System.err.printf(Locale.US, "%s baseline MAE %.6f exceeds the 0.12 hard ceiling%n", result.name, result.mae);
                    writeReport(boardDirectory.resolve("diff-report.json"), results);
                    writeBoards(boardDirectory, results);
                    System.exit(1);
                }
                result.maeLimit = Math.min(0.12, Math.max(DEFAULT_MAE, result.mae * 1.5));
            }
            writeCalibratedThresholds(thresholdsPath, results);
        }

        writeBoards(boardDirectory, results);
        writeReport(boardDirectory.resolve("diff-report.json"), results);
        boolean failed = false;
        for (Result result : results) {
            failed |= !result.passed();
            System.out.printf(
                Locale.US,
                "%s %s mae=%.6f budget=%.6f size=%dx%d reference=%dx%d heightBudget=%d%n",
                result.passed() ? "PASS" : "FAIL",
                result.name,
                result.mae,
                result.maeLimit,
                result.app.getWidth(),
                result.app.getHeight(),
                result.reference.getWidth(),
                result.reference.getHeight(),
                result.maxHeightDeltaPx
            );
        }
        System.out.println("Report: " + boardDirectory.resolve("diff-report.json"));
        if (failed) System.exit(1);
    }

    private static Properties loadThresholds(Path path) throws IOException {
        Properties properties = new Properties();
        if (Files.isRegularFile(path)) {
            try (var input = Files.newInputStream(path)) {
                properties.load(input);
            }
        }
        return properties;
    }

    private static double maeBudget(Properties properties, String state) {
        return Double.parseDouble(properties.getProperty(state + ".mae",
            properties.getProperty(moduleKey(state) + ".mae",
                properties.getProperty("default.mae", Double.toString(DEFAULT_MAE)))));
    }

    private static int heightBudget(Properties properties, String state) {
        String exact = properties.getProperty(state + ".maxHeightDeltaPx");
        if (exact != null) return Integer.parseInt(exact);
        String module = moduleKey(state);
        String moduleOverride = properties.getProperty(module + ".maxHeightDeltaPx");
        if (moduleOverride != null) return Integer.parseInt(moduleOverride);
        return switch (module) {
            case "M1", "M4" -> 12;
            case "M7", "M9" -> 3;
            default -> Integer.parseInt(properties.getProperty("default.maxHeightDeltaPx", "6"));
        };
    }

    private static String moduleKey(String state) {
        int dash = state.indexOf('-');
        return dash < 0 ? state : state.substring(0, dash);
    }

    private static boolean hasCoverBand(String state) {
        return switch (moduleKey(state)) {
            case "M2", "M4", "M5", "M6", "M9" -> true;
            default -> false;
        };
    }

    private static BufferedImage readImage(Path path) throws IOException {
        BufferedImage image = ImageIO.read(path.toFile());
        if (image == null) throw new IOException("Unsupported image: " + path);
        return image;
    }

    /** Writes an amplified red diff when supplied and returns normalized RGB MAE. */
    private static double compare(BufferedImage reference, BufferedImage app, BufferedImage diff, Double heightFraction) {
        int width = Math.max(reference.getWidth(), app.getWidth());
        int fullHeight = Math.max(reference.getHeight(), app.getHeight());
        int height = heightFraction == null
            ? fullHeight
            : Math.max(1, (int) Math.round(fullHeight * heightFraction));
        long total = 0;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                boolean hasReference = x < reference.getWidth() && y < reference.getHeight();
                boolean hasApp = x < app.getWidth() && y < app.getHeight();
                int referenceRgb = hasReference ? reference.getRGB(x, y) : 0;
                int appRgb = hasApp ? app.getRGB(x, y) : 0;
                int red = hasReference && hasApp ? Math.abs(((referenceRgb >> 16) & 0xff) - ((appRgb >> 16) & 0xff)) : 255;
                int green = hasReference && hasApp ? Math.abs(((referenceRgb >> 8) & 0xff) - ((appRgb >> 8) & 0xff)) : 255;
                int blue = hasReference && hasApp ? Math.abs((referenceRgb & 0xff) - (appRgb & 0xff)) : 255;
                total += red + green + blue;
                if (diff != null) {
                    int amplified = Math.min(255, (red + green + blue) * 2);
                    diff.setRGB(x, y, new Color(amplified, 0, 0).getRGB());
                }
            }
        }
        return total / (3.0 * 255.0 * width * height);
    }

    private static void writeBoards(Path directory, List<Result> results) throws IOException {
        for (Result result : results) {
            int refWidth = Math.max(1, result.reference.getWidth() / 2);
            int appWidth = Math.max(1, result.app.getWidth() / 2);
            int diffWidth = Math.max(1, result.diff.getWidth() / 2);
            int refHeight = Math.max(1, result.reference.getHeight() / 2);
            int appHeight = Math.max(1, result.app.getHeight() / 2);
            int diffHeight = Math.max(1, result.diff.getHeight() / 2);
            int header = 28;
            BufferedImage board = new BufferedImage(
                refWidth + appWidth + diffWidth,
                header + Math.max(refHeight, Math.max(appHeight, diffHeight)),
                BufferedImage.TYPE_INT_RGB
            );
            Graphics2D graphics = board.createGraphics();
            graphics.setColor(new Color(24, 24, 28));
            graphics.fillRect(0, 0, board.getWidth(), board.getHeight());
            graphics.setColor(Color.WHITE);
            graphics.drawString("Reference | Emulator | amplified difference", 8, 18);
            graphics.drawImage(result.reference.getScaledInstance(refWidth, refHeight, Image.SCALE_SMOOTH), 0, header, null);
            graphics.drawImage(result.app.getScaledInstance(appWidth, appHeight, Image.SCALE_SMOOTH), refWidth, header, null);
            graphics.drawImage(result.diff.getScaledInstance(diffWidth, diffHeight, Image.SCALE_FAST), refWidth + appWidth, header, null);
            graphics.dispose();
            ImageIO.write(board, "png", directory.resolve(result.name + "-board.png").toFile());
        }
    }

    private static void writeReport(Path path, List<Result> results) throws IOException {
        StringBuilder json = new StringBuilder();
        json.append("{\n  \"states\": [\n");
        for (int i = 0; i < results.size(); i++) {
            Result result = results.get(i);
            json.append("    {")
                .append("\"name\":\"").append(jsonEscape(result.name)).append("\",")
                .append("\"pass\":").append(result.passed()).append(',')
                .append("\"mae\":").append(String.format(Locale.US, "%.8f", result.mae)).append(',')
                .append("\"maeLimit\":").append(String.format(Locale.US, "%.8f", result.maeLimit)).append(',')
                .append("\"coverBandMae\":");
            if (result.coverMae == null) json.append("null");
            else json.append(String.format(Locale.US, "%.8f", result.coverMae));
            json.append(",\"appWidth\":").append(result.app.getWidth())
                .append(",\"appHeight\":").append(result.app.getHeight())
                .append(",\"referenceWidth\":").append(result.reference.getWidth())
                .append(",\"referenceHeight\":").append(result.reference.getHeight())
                .append(",\"maxHeightDeltaPx\":").append(result.maxHeightDeltaPx)
                .append(",\"board\":\"").append(jsonEscape(result.name + "-board.png")).append("\"}");
            if (i + 1 < results.size()) json.append(',');
            json.append('\n');
        }
        boolean pass = results.stream().allMatch(Result::passed);
        json.append("  ],\n  \"pass\": ").append(pass).append("\n}\n");
        Files.writeString(path, json.toString());
    }

    private static void writeCalibratedThresholds(Path path, List<Result> results) throws IOException {
        Properties properties = new Properties();
        double defaultMae = results.stream().mapToDouble(result -> result.maeLimit).max().orElse(DEFAULT_MAE);
        properties.setProperty("default.mae", String.format(Locale.US, "%.6f", defaultMae));
        properties.setProperty("default.maxHeightDeltaPx", "6");
        for (Result result : results) {
            properties.setProperty(result.name + ".mae", String.format(Locale.US, "%.6f", result.maeLimit));
            properties.setProperty(result.name + ".maxHeightDeltaPx", Integer.toString(result.maxHeightDeltaPx));
        }
        if (path.getParent() != null) Files.createDirectories(path.getParent());
        try (var output = Files.newOutputStream(path)) {
            properties.store(output, "Calibrated Discover visual-lock budgets");
        }
        System.out.println("Calibrated thresholds: " + path);
    }

    private static String jsonEscape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static final class FileList {
        final List<Path> files;

        FileList(Path directory) throws IOException {
            if (!Files.isDirectory(directory)) throw new IOException("Missing app image directory: " + directory);
            try (var stream = Files.list(directory)) {
                files = stream
                    .filter(path -> path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".png"))
                    .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                    .toList();
            }
        }
    }
}
