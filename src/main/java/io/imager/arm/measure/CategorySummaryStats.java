package io.imager.arm.measure;

import io.imager.arm.model.CategoryDefinition;
import io.imager.arm.model.TaxonomyRegistry;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Per-category descriptive statistics over particle primary diameter values.
 */
public class CategorySummaryStats {
    public static final String ALL_UUID = "ALL";

    public final String categoryUuid;
    public final String categoryKey;
    public final String categoryName;
    public final String unit;
    public final int count;
    public final double countPercent;
    public final double mean;
    public final double stdDev;
    public final double min;
    public final double d10;
    public final double d50;
    public final double d90;
    public final double max;

    public CategorySummaryStats(String categoryUuid,
                                String categoryKey,
                                String categoryName,
                                String unit,
                                int count,
                                double countPercent,
                                double mean,
                                double stdDev,
                                double min,
                                double d10,
                                double d50,
                                double d90,
                                double max) {
        this.categoryUuid = categoryUuid;
        this.categoryKey = categoryKey;
        this.categoryName = categoryName;
        this.unit = unit;
        this.count = count;
        this.countPercent = countPercent;
        this.mean = mean;
        this.stdDev = stdDev;
        this.min = min;
        this.d10 = d10;
        this.d50 = d50;
        this.d90 = d90;
        this.max = max;
    }

    public static List<CategorySummaryStats> summarize(List<ParticleMeasurement> measurements,
                                                       TaxonomyRegistry registry,
                                                       String localeTag) {
        Map<String, List<Double>> grouped = new LinkedHashMap<String, List<Double>>();
        Map<String, String> keys = new LinkedHashMap<String, String>();
        Map<String, String> names = new LinkedHashMap<String, String>();

        String effectiveLocale = (localeTag == null || localeTag.trim().isEmpty())
                ? (registry != null ? registry.getPreferredLocale() : "zh-CN")
                : localeTag;

        if (registry != null) {
            for (CategoryDefinition def : registry.getAll()) {
                grouped.put(def.getId(), new ArrayList<Double>());
                keys.put(def.getId(), def.getKey());
                names.put(def.getId(), def.resolveDisplayName(effectiveLocale));
            }
        }

        List<Double> allValues = new ArrayList<Double>();
        String unit = "px";
        if (measurements != null) {
            for (ParticleMeasurement pm : measurements) {
                if (pm.unit != null && !pm.unit.trim().isEmpty()) {
                    unit = pm.unit;
                }
                if (!Double.isFinite(pm.diameter)) {
                    continue;
                }
                allValues.add(pm.diameter);
                List<Double> bucket = grouped.get(pm.categoryUuid);
                if (bucket == null) {
                    bucket = new ArrayList<Double>();
                    grouped.put(pm.categoryUuid, bucket);
                    keys.put(pm.categoryUuid, pm.categoryKey);
                    names.put(pm.categoryUuid, pm.categoryName);
                }
                bucket.add(pm.diameter);
            }
        }

        int totalCount = allValues.size();
        List<CategorySummaryStats> rows = new ArrayList<CategorySummaryStats>();
        for (Map.Entry<String, List<Double>> entry : grouped.entrySet()) {
            String uuid = entry.getKey();
            List<Double> values = entry.getValue();
            if (values.isEmpty()) {
                continue;
            }
            rows.add(buildRow(uuid, keys.get(uuid), names.get(uuid), unit, values, totalCount));
        }

        String allLabel = effectiveLocale.toLowerCase().startsWith("zh") ? "全部汇总" : "All";
        rows.add(buildRow(ALL_UUID, "all", allLabel, unit, allValues, totalCount));
        return rows;
    }

    private static CategorySummaryStats buildRow(String uuid,
                                                 String key,
                                                 String name,
                                                 String unit,
                                                 List<Double> values,
                                                 int totalCount) {
        int n = values.size();
        double pct = totalCount > 0 ? (100.0 * n / totalCount) : 0.0;
        if (n == 0) {
            return new CategorySummaryStats(
                    uuid, key == null ? "" : key, name == null ? uuid : name, unit,
                    0, 0.0,
                    Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN
            );
        }
        double[] sorted = new double[n];
        double sum = 0.0;
        for (int i = 0; i < n; i++) {
            double v = values.get(i);
            sorted[i] = v;
            sum += v;
        }
        Arrays.sort(sorted);
        double mean = sum / n;
        double sqSum = 0.0;
        for (int i = 0; i < n; i++) {
            double d = sorted[i] - mean;
            sqSum += d * d;
        }
        double stdDev = n > 1 ? Math.sqrt(sqSum / (n - 1)) : 0.0;
        return new CategorySummaryStats(
                uuid,
                key == null ? "" : key,
                name == null ? uuid : name,
                unit,
                n,
                pct,
                mean,
                stdDev,
                sorted[0],
                percentile(sorted, 0.10),
                percentile(sorted, 0.50),
                percentile(sorted, 0.90),
                sorted[n - 1]
        );
    }

    /**
     * Linear-interpolated quantile over a non-empty sorted array.
     */
    public static double percentile(double[] sorted, double p) {
        if (sorted == null || sorted.length == 0) {
            return Double.NaN;
        }
        if (sorted.length == 1) {
            return sorted[0];
        }
        double clamped = Math.max(0.0, Math.min(1.0, p));
        double idx = clamped * (sorted.length - 1);
        int lo = (int) Math.floor(idx);
        int hi = (int) Math.ceil(idx);
        if (lo == hi) {
            return sorted[lo];
        }
        double frac = idx - lo;
        return sorted[lo] + frac * (sorted[hi] - sorted[lo]);
    }
}
