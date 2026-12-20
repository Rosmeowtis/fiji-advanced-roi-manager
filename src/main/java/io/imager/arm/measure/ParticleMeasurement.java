package io.imager.arm.measure;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Immutable per-ROI measurement record exported to CSV and ImageJ ResultsTable.
 * The ARM morphology fields are always present; {@link #imagejMeasurements}
 * carries the additional columns selected in ImageJ's Set Measurements dialog.
 */
public class ParticleMeasurement {
    public final String imageName;
    public final String roiUid;
    public final String roiName;
    public final String categoryUuid;
    public final String categoryKey;
    public final String categoryName;
    public final String roiType;
    public final String source;
    public final double diameter;
    public final double maxFeret;
    public final double minFeret;
    public final double feretAngle;
    public final double ecd;
    public final double length;
    public final double area;
    public final double perimeter;
    public final double circularity;
    public final double solidity;
    public final double aspectRatio;
    public final double centroidX;
    public final double centroidY;
    public final String unit;
    /** Native ImageJ columns selected at measurement time; keys already carry the IJ_ prefix. */
    public final Map<String, Double> imagejMeasurements;
    /** Native ImageJ row label when "Display label" is selected, otherwise null. */
    public final String imagejLabel;

    public ParticleMeasurement(String imageName,
                               String roiUid,
                               String roiName,
                               String categoryUuid,
                               String categoryKey,
                               String categoryName,
                               String roiType,
                               String source,
                               double diameter,
                               double maxFeret,
                               double minFeret,
                               double feretAngle,
                               double ecd,
                               double length,
                               double area,
                               double perimeter,
                               double circularity,
                               double solidity,
                               double aspectRatio,
                               double centroidX,
                               double centroidY,
                               String unit) {
        this(imageName, roiUid, roiName, categoryUuid, categoryKey, categoryName, roiType, source,
                diameter, maxFeret, minFeret, feretAngle, ecd, length, area, perimeter, circularity,
                solidity, aspectRatio, centroidX, centroidY, unit, null, null);
    }

    public ParticleMeasurement(String imageName,
                               String roiUid,
                               String roiName,
                               String categoryUuid,
                               String categoryKey,
                               String categoryName,
                               String roiType,
                               String source,
                               double diameter,
                               double maxFeret,
                               double minFeret,
                               double feretAngle,
                               double ecd,
                               double length,
                               double area,
                               double perimeter,
                               double circularity,
                               double solidity,
                               double aspectRatio,
                               double centroidX,
                               double centroidY,
                               String unit,
                               Map<String, Double> imagejMeasurements,
                               String imagejLabel) {
        this.imageName = imageName;
        this.roiUid = roiUid;
        this.roiName = roiName;
        this.categoryUuid = categoryUuid;
        this.categoryKey = categoryKey;
        this.categoryName = categoryName;
        this.roiType = roiType;
        this.source = source;
        this.diameter = diameter;
        this.maxFeret = maxFeret;
        this.minFeret = minFeret;
        this.feretAngle = feretAngle;
        this.ecd = ecd;
        this.length = length;
        this.area = area;
        this.perimeter = perimeter;
        this.circularity = circularity;
        this.solidity = solidity;
        this.aspectRatio = aspectRatio;
        this.centroidX = centroidX;
        this.centroidY = centroidY;
        this.unit = unit;
        this.imagejMeasurements = imagejMeasurements == null || imagejMeasurements.isEmpty()
                ? Collections.<String, Double>emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<String, Double>(imagejMeasurements));
        this.imagejLabel = imagejLabel;
    }

    /** Returns a copy enriched with native ImageJ measurement columns. */
    public ParticleMeasurement withImageJMeasurements(Map<String, Double> nativeColumns, String nativeLabel) {
        return new ParticleMeasurement(imageName, roiUid, roiName, categoryUuid, categoryKey, categoryName,
                roiType, source, diameter, maxFeret, minFeret, feretAngle, ecd, length, area, perimeter,
                circularity, solidity, aspectRatio, centroidX, centroidY, unit, nativeColumns, nativeLabel);
    }
}
