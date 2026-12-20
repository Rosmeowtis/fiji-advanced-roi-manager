package io.imager.arm.render;

import ij.gui.Line;
import ij.gui.Roi;
import ij.process.FloatPolygon;
import io.imager.arm.model.AnnotationDocument;
import io.imager.arm.model.ManagedRoi;
import io.imager.arm.model.TaxonomyRegistry;

import java.awt.geom.Line2D;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure geometric hit-testing for point-click and marquee box selection of
 * both area ROIs (polygons, ovals, rects) and line ROIs (straight lines, polylines).
 */
public final class RoiHitTester {
    private RoiHitTester() {
    }

    /**
     * Finds the best visible ROI hit at image coordinates {@code (imgX, imgY)}.
     * Lines within {@code lineToleranceImgPx} take priority (closest wins);
     * otherwise the smallest-area containing ROI wins so small particles nested
     * inside larger agglomerates remain selectable.
     */
    public static ManagedRoi hitTestPoint(AnnotationDocument doc,
                                          TaxonomyRegistry registry,
                                          double imgX,
                                          double imgY,
                                          double lineToleranceImgPx) {
        if (doc == null) {
            return null;
        }
        double tol = Math.max(1.0, lineToleranceImgPx);
        ManagedRoi bestLine = null;
        double bestLineDist = tol;
        ManagedRoi bestArea = null;
        double bestAreaVal = Double.MAX_VALUE;

        int ix = (int) Math.round(imgX);
        int iy = (int) Math.round(imgY);

        for (ManagedRoi mr : doc.getRois()) {
            if (!doc.isCategoryVisible(mr, registry)) {
                continue;
            }
            Roi roi = mr.getRoi();
            if (roi == null) {
                continue;
            }
            if (roi.isLine()) {
                double d = distanceToLineRoi(roi, imgX, imgY);
                if (d <= bestLineDist) {
                    bestLineDist = d;
                    bestLine = mr;
                }
            } else {
                Rectangle2D.Double b = roi.getFloatBounds();
                if (imgX < b.x - 1.0 || imgX > b.x + b.width + 1.0
                        || imgY < b.y - 1.0 || imgY > b.y + b.height + 1.0) {
                    continue;
                }
                if (roi.contains(ix, iy) || roi.containsPoint(imgX, imgY)) {
                    double area = Math.max(0.0, b.width) * Math.max(0.0, b.height);
                    if (area < bestAreaVal) {
                        bestAreaVal = area;
                        bestArea = mr;
                    }
                }
            }
        }
        return bestLine != null ? bestLine : bestArea;
    }

    /**
     * Finds all visible ROIs selected by {@code box}.
     *
     * @param requireFullContainment {@code true} for left-to-right CONTAIN mode,
     *                               {@code false} for right-to-left INTERSECT mode.
     */
    public static List<String> hitTestBox(AnnotationDocument doc,
                                          TaxonomyRegistry registry,
                                          Rectangle2D.Double box,
                                          boolean requireFullContainment) {
        List<String> hits = new ArrayList<String>();
        if (doc == null || box == null) {
            return hits;
        }
        double bx1 = Math.min(box.x, box.x + box.width);
        double by1 = Math.min(box.y, box.y + box.height);
        double bx2 = Math.max(box.x, box.x + box.width);
        double by2 = Math.max(box.y, box.y + box.height);
        Rectangle2D.Double normBox = new Rectangle2D.Double(bx1, by1, bx2 - bx1, by2 - by1);

        for (ManagedRoi mr : doc.getRois()) {
            if (!doc.isCategoryVisible(mr, registry)) {
                continue;
            }
            Roi roi = mr.getRoi();
            if (roi == null) {
                continue;
            }
            Rectangle2D.Double rb = computeGeometryBounds(roi);
            if (requireFullContainment) {
                if (rb.x >= normBox.x && rb.x + rb.width <= normBox.x + normBox.width
                        && rb.y >= normBox.y && rb.y + rb.height <= normBox.y + normBox.height) {
                    hits.add(mr.getUid());
                }
            } else {
                if (intersectsPrecisely(roi, rb, normBox)) {
                    hits.add(mr.getUid());
                }
            }
        }
        return hits;
    }

    private static Rectangle2D.Double computeGeometryBounds(Roi roi) {
        if (roi instanceof Line) {
            Line l = (Line) roi;
            double x1 = Math.min(l.x1d, l.x2d);
            double y1 = Math.min(l.y1d, l.y2d);
            double x2 = Math.max(l.x1d, l.x2d);
            double y2 = Math.max(l.y1d, l.y2d);
            return new Rectangle2D.Double(x1, y1, x2 - x1, y2 - y1);
        }
        return roi.getFloatBounds();
    }

    private static boolean boxesOverlap(Rectangle2D.Double a, Rectangle2D.Double b) {
        return a.x <= b.x + b.width
                && a.x + a.width >= b.x
                && a.y <= b.y + b.height
                && a.y + a.height >= b.y;
    }

    private static boolean intersectsPrecisely(Roi roi, Rectangle2D.Double roiBounds, Rectangle2D.Double box) {
        if (!boxesOverlap(roiBounds, box)) {
            return false;
        }
        if (roi instanceof Line) {
            Line l = (Line) roi;
            return segmentIntersectsBox(l.x1d, l.y1d, l.x2d, l.y2d, box);
        }
        if (roi.isLine()) {
            FloatPolygon fp = roi.getFloatPolygon();
            if (fp == null || fp.npoints == 0) {
                return false;
            }
            if (fp.npoints == 1) {
                return pointInBox(fp.xpoints[0], fp.ypoints[0], box);
            }
            for (int i = 0; i < fp.npoints - 1; i++) {
                if (segmentIntersectsBox(fp.xpoints[i], fp.ypoints[i], fp.xpoints[i + 1], fp.ypoints[i + 1], box)) {
                    return true;
                }
            }
            return false;
        }

        // Area ROI: check polygon vertices/edges and box corners (handles concave L-shapes cleanly).
        FloatPolygon fp = roi.getFloatPolygon();
        if (fp != null && fp.npoints >= 2) {
            for (int i = 0; i < fp.npoints; i++) {
                if (pointInBox(fp.xpoints[i], fp.ypoints[i], box)) {
                    return true;
                }
            }
            for (int i = 0; i < fp.npoints; i++) {
                int j = (i + 1) % fp.npoints;
                if (segmentIntersectsBox(fp.xpoints[i], fp.ypoints[i], fp.xpoints[j], fp.ypoints[j], box)) {
                    return true;
                }
            }
            double cx = box.x + box.width / 2.0;
            double cy = box.y + box.height / 2.0;
            return roi.containsPoint(box.x, box.y)
                    || roi.containsPoint(box.x + box.width, box.y)
                    || roi.containsPoint(box.x, box.y + box.height)
                    || roi.containsPoint(box.x + box.width, box.y + box.height)
                    || roi.containsPoint(cx, cy);
        }
        return true;
    }

    private static boolean pointInBox(double x, double y, Rectangle2D.Double box) {
        return x >= box.x && x <= box.x + box.width && y >= box.y && y <= box.y + box.height;
    }

    private static boolean segmentIntersectsBox(double x1, double y1, double x2, double y2, Rectangle2D.Double box) {
        if (pointInBox(x1, y1, box) || pointInBox(x2, y2, box)) {
            return true;
        }
        double bx1 = box.x;
        double by1 = box.y;
        double bx2 = box.x + box.width;
        double by2 = box.y + box.height;
        Line2D.Double seg = new Line2D.Double(x1, y1, x2, y2);
        return seg.intersectsLine(bx1, by1, bx2, by1)
                || seg.intersectsLine(bx2, by1, bx2, by2)
                || seg.intersectsLine(bx2, by2, bx1, by2)
                || seg.intersectsLine(bx1, by2, bx1, by1);
    }

    private static double distanceToLineRoi(Roi roi, double px, double py) {
        if (roi instanceof Line) {
            Line l = (Line) roi;
            return Line2D.ptSegDist(l.x1d, l.y1d, l.x2d, l.y2d, px, py);
        }
        FloatPolygon fp = roi.getFloatPolygon();
        if (fp == null || fp.npoints == 0) {
            return Double.MAX_VALUE;
        }
        if (fp.npoints == 1) {
            return Math.hypot(px - fp.xpoints[0], py - fp.ypoints[0]);
        }
        double minDist = Double.MAX_VALUE;
        for (int i = 0; i < fp.npoints - 1; i++) {
            double d = Line2D.ptSegDist(fp.xpoints[i], fp.ypoints[i], fp.xpoints[i + 1], fp.ypoints[i + 1], px, py);
            if (d < minDist) {
                minDist = d;
            }
        }
        return minDist;
    }
}
