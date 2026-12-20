package io.imager.arm.measure;

import ij.measure.Measurements;
import ij.measure.ResultsTable;
import ij.plugin.filter.Analyzer;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Exports particle measurements and category summary statistics to UTF-8 BOM CSV
 * (friendly to Windows Excel) and ImageJ {@link ResultsTable}.
 */
public final class CsvExporter {
    private static final String UTF8_BOM = "\uFEFF";

    private CsvExporter() {
    }

    public static void exportParticlesCsv(File file, List<ParticleMeasurement> rows) throws IOException {
        exportParticlesCsv(file, rows, collectImageJColumns(rows));
    }

    private static void exportParticlesCsv(File file, List<ParticleMeasurement> rows, List<String> imagejColumns) throws IOException {
        ensureParent(file);
        try (Writer writer = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8))) {
            writer.write(UTF8_BOM);
            writer.write("ImageName,RoiUID,RoiName,CategoryUUID,CategoryKey,CategoryName,RoiType,Source,"
                    + "Diameter,MaxFeret,MinFeret,FeretAngle,ECD,Length,Area,Perimeter,Circularity,Solidity,"
                    + "AspectRatio,CentroidX,CentroidY,Unit");
            for (String column : imagejColumns) {
                writer.write(',');
                writer.write(csv(column));
            }
            writer.write("\r\n");
            if (rows != null) {
                for (ParticleMeasurement r : rows) {
                    writer.write(csv(r.imageName)); writer.write(',');
                    writer.write(csv(r.roiUid)); writer.write(',');
                    writer.write(csv(r.roiName)); writer.write(',');
                    writer.write(csv(r.categoryUuid)); writer.write(',');
                    writer.write(csv(r.categoryKey)); writer.write(',');
                    writer.write(csv(r.categoryName)); writer.write(',');
                    writer.write(csv(r.roiType)); writer.write(',');
                    writer.write(csv(r.source)); writer.write(',');
                    writer.write(num(r.diameter)); writer.write(',');
                    writer.write(num(r.maxFeret)); writer.write(',');
                    writer.write(num(r.minFeret)); writer.write(',');
                    writer.write(num(r.feretAngle)); writer.write(',');
                    writer.write(num(r.ecd)); writer.write(',');
                    writer.write(num(r.length)); writer.write(',');
                    writer.write(num(r.area)); writer.write(',');
                    writer.write(num(r.perimeter)); writer.write(',');
                    writer.write(num(r.circularity)); writer.write(',');
                    writer.write(num(r.solidity)); writer.write(',');
                    writer.write(num(r.aspectRatio)); writer.write(',');
                    writer.write(num(r.centroidX)); writer.write(',');
                    writer.write(num(r.centroidY)); writer.write(',');
                    writer.write(csv(r.unit));
                    for (String column : imagejColumns) {
                        writer.write(',');
                        if (ImageJMeasurementService.LABEL_COLUMN.equals(column)) {
                            writer.write(csv(r.imagejLabel));
                        } else {
                            writer.write(numOrEmpty(r.imagejMeasurements, column));
                        }
                    }
                    writer.write("\r\n");
                }
            }
        }
    }

    public static void exportSummaryCsv(File file, String imageName, List<CategorySummaryStats> rows) throws IOException {
        ensureParent(file);
        try (Writer writer = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8))) {
            writer.write(UTF8_BOM);
            writer.write("ImageName,CategoryUUID,CategoryKey,CategoryName,Count,CountPercent,Mean,SD,Min,D10,D50,D90,Max,Unit\r\n");
            if (rows != null) {
                for (CategorySummaryStats r : rows) {
                    writer.write(csv(imageName)); writer.write(',');
                    writer.write(csv(r.categoryUuid)); writer.write(',');
                    writer.write(csv(r.categoryKey)); writer.write(',');
                    writer.write(csv(r.categoryName)); writer.write(',');
                    writer.write(String.valueOf(r.count)); writer.write(',');
                    writer.write(num(r.countPercent)); writer.write(',');
                    writer.write(num(r.mean)); writer.write(',');
                    writer.write(num(r.stdDev)); writer.write(',');
                    writer.write(num(r.min)); writer.write(',');
                    writer.write(num(r.d10)); writer.write(',');
                    writer.write(num(r.d50)); writer.write(',');
                    writer.write(num(r.d90)); writer.write(',');
                    writer.write(num(r.max)); writer.write(',');
                    writer.write(csv(r.unit));
                    writer.write("\r\n");
                }
            }
        }
    }

    public static List<File> exportSplitByCategory(File dir, String baseName, List<ParticleMeasurement> rows) throws IOException {
        List<File> written = new ArrayList<File>();
        if (dir == null || rows == null || rows.isEmpty()) {
            return written;
        }
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("Failed to create output directory: " + dir.getAbsolutePath());
        }
        List<String> imagejColumns = collectImageJColumns(rows);
        Map<String, List<ParticleMeasurement>> byCat = new LinkedHashMap<String, List<ParticleMeasurement>>();
        for (ParticleMeasurement pm : rows) {
            List<ParticleMeasurement> bucket = byCat.get(pm.categoryUuid);
            if (bucket == null) {
                bucket = new ArrayList<ParticleMeasurement>();
                byCat.put(pm.categoryUuid, bucket);
            }
            bucket.add(pm);
        }
        for (Map.Entry<String, List<ParticleMeasurement>> e : byCat.entrySet()) {
            ParticleMeasurement sample = e.getValue().get(0);
            String rawSlug = (sample.categoryKey != null && !sample.categoryKey.isEmpty())
                    ? sample.categoryKey
                    : (sample.categoryUuid.length() >= 8 ? sample.categoryUuid.substring(0, 8) : sample.categoryUuid);
            String slug = sanitizeFileName(rawSlug);
            File out = new File(dir, sanitizeFileName(baseName) + "_" + slug + ".csv");
            exportParticlesCsv(out, e.getValue(), imagejColumns);
            written.add(out);
        }
        return written;
    }

    public static ResultsTable populateResultsTable(List<ParticleMeasurement> rows, String windowTitle) {
        ResultsTable rt = new ResultsTable();
        int flags = Analyzer.getMeasurements();
        int precision = Analyzer.getPrecision();
        rt.setPrecision((flags & Measurements.SCIENTIFIC_NOTATION) != 0 ? -precision : precision);
        rt.setNaNEmptyCells((flags & Measurements.NaN_EMPTY_CELLS) != 0);
        if (rows != null) {
            for (ParticleMeasurement r : rows) {
                rt.incrementCounter();
                rt.addValue("ImageName", r.imageName == null ? "" : r.imageName);
                rt.addValue("RoiUID", r.roiUid == null ? "" : r.roiUid);
                rt.addValue("RoiName", r.roiName == null ? "" : r.roiName);
                rt.addValue("CategoryUUID", r.categoryUuid == null ? "" : r.categoryUuid);
                rt.addValue("CategoryName", r.categoryName == null ? "" : r.categoryName);
                rt.addValue("RoiType", r.roiType == null ? "" : r.roiType);
                rt.addValue("Source", r.source == null ? "" : r.source);
                rt.addValue("Diameter", r.diameter);
                rt.addValue("MaxFeret", r.maxFeret);
                rt.addValue("MinFeret", r.minFeret);
                rt.addValue("FeretAngle", r.feretAngle);
                rt.addValue("ECD", r.ecd);
                rt.addValue("Length", r.length);
                rt.addValue("Area", r.area);
                rt.addValue("Perimeter", r.perimeter);
                rt.addValue("Circularity", r.circularity);
                rt.addValue("Solidity", r.solidity);
                rt.addValue("AspectRatio", r.aspectRatio);
                rt.addValue("CentroidX", r.centroidX);
                rt.addValue("CentroidY", r.centroidY);
                rt.addValue("Unit", r.unit == null ? "" : r.unit);
                for (Map.Entry<String, Double> nativeColumn : r.imagejMeasurements.entrySet()) {
                    rt.addValue(nativeColumn.getKey(), nativeColumn.getValue() == null ? Double.NaN : nativeColumn.getValue());
                }
                if (r.imagejLabel != null) {
                    rt.addValue(ImageJMeasurementService.LABEL_COLUMN, r.imagejLabel);
                }
            }
        }
        if (windowTitle != null && !windowTitle.trim().isEmpty()) {
            rt.show(windowTitle);
        }
        return rt;
    }

    private static List<String> collectImageJColumns(List<ParticleMeasurement> rows) {
        Map<String, Boolean> seen = new LinkedHashMap<String, Boolean>();
        if (rows != null) {
            for (ParticleMeasurement r : rows) {
                if (r == null) {
                    continue;
                }
                for (String key : r.imagejMeasurements.keySet()) {
                    seen.put(key, Boolean.TRUE);
                }
                if (r.imagejLabel != null) {
                    seen.put(ImageJMeasurementService.LABEL_COLUMN, Boolean.TRUE);
                }
            }
        }
        return new ArrayList<String>(seen.keySet());
    }

    private static String numOrEmpty(Map<String, Double> values, String key) {
        Double value = values == null ? null : values.get(key);
        return value == null ? "" : num(value.doubleValue());
    }

    private static void ensureParent(File file) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Failed to create directory: " + parent.getAbsolutePath());
        }
    }

    private static String num(double v) {
        if (!Double.isFinite(v)) {
            return "";
        }
        return String.format(Locale.ROOT, "%.6f", v);
    }

    private static String csv(String value) {
        if (value == null) {
            return "";
        }
        boolean needsQuote = value.indexOf(',') >= 0
                || value.indexOf('"') >= 0
                || value.indexOf('\n') >= 0
                || value.indexOf('\r') >= 0;
        if (!needsQuote) {
            return value;
        }
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }

    public static String sanitizeFileName(String s) {
        if (s == null || s.trim().isEmpty()) {
            return "output";
        }
        return s.replaceAll("[\\\\/:*?\"<>|]+", "_").trim();
    }
}
