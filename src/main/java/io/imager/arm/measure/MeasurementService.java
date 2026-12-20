package io.imager.arm.measure;

import ij.ImagePlus;
import ij.gui.Line;
import ij.gui.Roi;
import ij.measure.Calibration;
import ij.measure.Measurements;
import ij.process.ByteProcessor;
import ij.process.FloatPolygon;
import ij.process.ImageStatistics;
import io.imager.arm.model.AnnotationDocument;
import io.imager.arm.model.CategoryDefinition;
import io.imager.arm.model.ManagedRoi;
import io.imager.arm.model.TaxonomyRegistry;

import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.List;

/**
 * Computes calibrated morphological metrics for mixed polygon/area and line ROIs
 * without mutating the active ROI on the source {@link ImagePlus}.
 */
public final class MeasurementService {
    private static final int STATS_OPTIONS = Measurements.AREA | Measurements.CENTROID | Measurements.ELLIPSE;

    private MeasurementService() {
    }

    public static List<ParticleMeasurement> measureAll(ImagePlus imp,
                                                       AnnotationDocument doc,
                                                       TaxonomyRegistry registry,
                                                       DiameterMetric metric,
                                                       String localeTag) {
        List<ParticleMeasurement> results = new ArrayList<ParticleMeasurement>();
        if (imp == null || doc == null || registry == null) {
            return results;
        }
        DiameterMetric effectiveMetric = metric == null ? DiameterMetric.MAX_FERET : metric;
        String effectiveLocale = (localeTag == null || localeTag.trim().isEmpty())
                ? registry.getPreferredLocale()
                : localeTag;
        Calibration cal = imp.getCalibration() != null ? imp.getCalibration().copy() : new Calibration();
        String unit = safeUnit(cal);
        ImagePlus calHolder = new ImagePlus("cal-holder", new ByteProcessor(1, 1));
        calHolder.setCalibration(cal);

        for (ManagedRoi mr : doc.getRois()) {
            results.add(measureOne(imp.getTitle(), cal, calHolder, unit, mr, registry, effectiveMetric, effectiveLocale));
        }
        return results;
    }

    public static ParticleMeasurement measureOne(String imageName,
                                                 Calibration cal,
                                                 ImagePlus calHolder,
                                                 String unit,
                                                 ManagedRoi mr,
                                                 TaxonomyRegistry registry,
                                                 DiameterMetric metric,
                                                 String localeTag) {
        CategoryDefinition cat = registry.getById(mr.getCategoryUuid());
        String catUuid = mr.getCategoryUuid() != null ? mr.getCategoryUuid() : (cat != null ? cat.getId() : "");
        String catKey = cat != null ? cat.getKey() : "";
        String catName = cat != null ? cat.resolveDisplayName(localeTag) : catUuid;

        Roi original = mr.getRoi();
        if (original == null) {
            return emptyMeasurement(imageName, mr, catUuid, catKey, catName, unit);
        }

        double pw = cal.pixelWidth > 0.0 ? cal.pixelWidth : 1.0;
        double ph = cal.pixelHeight > 0.0 ? cal.pixelHeight : 1.0;

        if (original.isLine()) {
            Roi lineCopy = (Roi) original.clone();
            lineCopy.setImage(calHolder);
            double length = lineCopy.getLength();
            double cx;
            double cy;
            if (original instanceof Line) {
                Line l = (Line) original;
                cx = ((l.x1d + l.x2d) * 0.5) * pw;
                cy = ((l.y1d + l.y2d) * 0.5) * ph;
            } else {
                Rectangle b = original.getBounds();
                cx = (b.x + b.width * 0.5) * pw;
                cy = (b.y + b.height * 0.5) * ph;
            }
            return new ParticleMeasurement(
                    imageName,
                    mr.getUid(),
                    mr.getName(),
                    catUuid,
                    catKey,
                    catName,
                    mr.getRoiTypeLabel(),
                    mr.getSource(),
                    length,
                    Double.NaN,
                    Double.NaN,
                    Double.NaN,
                    Double.NaN,
                    length,
                    Double.NaN,
                    length,
                    Double.NaN,
                    Double.NaN,
                    Double.NaN,
                    cx,
                    cy,
                    unit
            );
        }

        // Area ROI: measure on a compact local ByteProcessor to avoid full-image clones and side effects.
        Roi copy = (Roi) original.clone();
        Rectangle bounds = copy.getBounds();
        int ox = bounds.x - 1;
        int oy = bounds.y - 1;
        int localW = Math.max(1, bounds.width + 2);
        int localH = Math.max(1, bounds.height + 2);

        ByteProcessor localBp = new ByteProcessor(localW, localH);
        Roi localRoi = (Roi) copy.clone();
        localRoi.setLocation(copy.getBounds().x - ox, copy.getBounds().y - oy);
        localBp.setRoi(localRoi);
        ImageStatistics stats = ImageStatistics.getStatistics(localBp, STATS_OPTIONS, cal);

        copy.setImage(calHolder);
        double[] feretValues = copy.getFeretValues();
        double maxFeret = (feretValues != null && feretValues.length >= 3) ? feretValues[0] : Double.NaN;
        double feretAngle = (feretValues != null && feretValues.length >= 3) ? feretValues[1] : Double.NaN;
        double minFeret = (feretValues != null && feretValues.length >= 3) ? feretValues[2] : Double.NaN;

        double area = stats != null ? stats.area : Double.NaN;
        double perimeter = copy.getLength();
        double ecd = (Double.isFinite(area) && area > 0.0) ? 2.0 * Math.sqrt(area / Math.PI) : Double.NaN;
        double circularity = (Double.isFinite(area) && Double.isFinite(perimeter) && perimeter > 0.0)
                ? Math.min(1.0, (4.0 * Math.PI * area) / (perimeter * perimeter))
                : Double.NaN;
        double aspectRatio = (stats != null && stats.minor > 0.0) ? (stats.major / stats.minor) : Double.NaN;

        double solidity = Double.NaN;
        FloatPolygon hull = copy.getFloatConvexHull();
        if (hull != null && hull.npoints >= 3 && Double.isFinite(area) && area > 0.0) {
            double hullAreaPx = polygonArea(hull);
            double hullAreaCal = hullAreaPx * pw * ph;
            if (hullAreaCal > 0.0) {
                solidity = Math.min(1.0, area / hullAreaCal);
            }
        }

        double centroidX = stats != null ? (stats.xCentroid + ox * pw) : (bounds.x + bounds.width * 0.5) * pw;
        double centroidY = stats != null ? (stats.yCentroid + oy * ph) : (bounds.y + bounds.height * 0.5) * ph;

        double primaryDiameter;
        switch (metric) {
            case ECD:
                primaryDiameter = ecd;
                break;
            case MIN_FERET:
                primaryDiameter = minFeret;
                break;
            case MAX_FERET:
            default:
                primaryDiameter = maxFeret;
                break;
        }

        return new ParticleMeasurement(
                imageName,
                mr.getUid(),
                mr.getName(),
                catUuid,
                catKey,
                catName,
                mr.getRoiTypeLabel(),
                mr.getSource(),
                primaryDiameter,
                maxFeret,
                minFeret,
                feretAngle,
                ecd,
                Double.NaN,
                area,
                perimeter,
                circularity,
                solidity,
                aspectRatio,
                centroidX,
                centroidY,
                unit
        );
    }

    private static double polygonArea(FloatPolygon p) {
        double sum = 0.0;
        int n = p.npoints;
        for (int i = 0; i < n; i++) {
            int j = (i + 1) % n;
            sum += (double) p.xpoints[i] * p.ypoints[j] - (double) p.xpoints[j] * p.ypoints[i];
        }
        return Math.abs(sum) * 0.5;
    }

    public static String safeUnit(Calibration cal) {
        if (cal == null) {
            return "px";
        }
        String u = cal.getUnit();
        if (u == null || u.trim().isEmpty()) {
            return "px";
        }
        return u.trim();
    }

    public static boolean isCalibrated(ImagePlus imp) {
        if (imp == null || imp.getCalibration() == null) {
            return false;
        }
        Calibration cal = imp.getCalibration();
        String u = cal.getUnit();
        return u != null && !u.trim().isEmpty()
                && !"pixel".equalsIgnoreCase(u.trim())
                && !"pixels".equalsIgnoreCase(u.trim())
                && !"px".equalsIgnoreCase(u.trim());
    }

    private static ParticleMeasurement emptyMeasurement(String imageName,
                                                        ManagedRoi mr,
                                                        String catUuid,
                                                        String catKey,
                                                        String catName,
                                                        String unit) {
        return new ParticleMeasurement(
                imageName, mr.getUid(), mr.getName(), catUuid, catKey, catName,
                mr.getRoiTypeLabel(), mr.getSource(),
                Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN,
                Double.NaN, Double.NaN, Double.NaN, Double.NaN, Double.NaN,
                Double.NaN, Double.NaN, Double.NaN, unit
        );
    }
}
