package io.imager.arm.measure;

/**
 * Immutable per-ROI measurement record exported to CSV and ImageJ ResultsTable.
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
    }
}
