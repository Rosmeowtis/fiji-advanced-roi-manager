package io.imager.arm.render;

import ij.ImagePlus;
import ij.gui.Overlay;
import ij.gui.Roi;
import ij.gui.TextRoi;
import io.imager.arm.model.AnnotationDocument;
import io.imager.arm.model.CategoryDefinition;
import io.imager.arm.model.ManagedRoi;
import io.imager.arm.model.TaxonomyRegistry;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.geom.Rectangle2D;
import java.util.List;

/**
 * Renders managed ROIs as a single ImageJ {@link Overlay} with per-category
 * stroke + translucent fill colors, selection highlights, optional labels,
 * and an optional live marquee selection rectangle.
 */
public class OverlayRenderer {
    private static final Color SELECT_OUTER_COLOR = new Color(0x00, 0xF5, 0xFF);
    private static final Color MARQUEE_CONTAIN_STROKE = new Color(0x38, 0xBD, 0xF8);
    private static final Color MARQUEE_CONTAIN_FILL = new Color(0x38, 0xBD, 0xF8, 42);
    private static final Color MARQUEE_INTERSECT_STROKE = new Color(0x22, 0xC5, 0x5E);
    private static final Color MARQUEE_INTERSECT_FILL = new Color(0x22, 0xC5, 0x5E, 42);

    private OverlayRenderer() {
    }

    public static void render(ImagePlus imp, AnnotationDocument doc, TaxonomyRegistry registry) {
        render(imp, doc, registry, null, true);
    }

    public static void render(ImagePlus imp,
                              AnnotationDocument doc,
                              TaxonomyRegistry registry,
                              Rectangle2D.Double marqueeBox,
                              boolean containMode) {
        if (imp == null || doc == null || registry == null) {
            return;
        }
        Overlay overlay = new Overlay();
        overlay.drawLabels(false);

        int fillAlpha = Math.round(255.0f * (doc.getFillOpacityPercent() / 100.0f));
        float baseStrokeWidth = doc.getStrokeWidth();
        boolean showLabels = doc.isShowLabels();
        String locale = registry.getPreferredLocale();
        Font labelFont = new Font("SansSerif", Font.BOLD, 11);

        List<ManagedRoi> rois = doc.getRois();
        for (int i = 0; i < rois.size(); i++) {
            ManagedRoi mr = rois.get(i);
            if (!doc.isCategoryVisible(mr, registry)) {
                continue;
            }
            Roi src = mr.getRoi();
            if (src == null) {
                continue;
            }
            CategoryDefinition cat = registry.getById(mr.getCategoryUuid());
            if (cat == null) {
                cat = registry.getDefaultCategory();
            }
            Color strokeColor = cat.getStrokeColor();
            boolean selected = doc.isSelected(mr.getUid());

            Roi display = (Roi) src.clone();
            display.setName(mr.getName());
            // Roi.setFillColor clears strokeColor for area ROIs, so stroke must be applied last.
            if (!display.isLine() && fillAlpha > 0) {
                display.setFillColor(cat.getFillColor(fillAlpha));
            } else {
                display.setFillColor(null);
            }
            display.setStrokeColor(strokeColor);
            display.setStrokeWidth(baseStrokeWidth);
            overlay.add(display);

            if (selected) {
                Roi highlight = (Roi) src.clone();
                highlight.setName("");
                highlight.setFillColor(null);
                highlight.setStrokeColor(SELECT_OUTER_COLOR);
                float[] dash = new float[]{6.0f, 3.0f};
                highlight.setStroke(new BasicStroke(
                        baseStrokeWidth + 2.0f,
                        BasicStroke.CAP_ROUND,
                        BasicStroke.JOIN_ROUND,
                        10.0f,
                        dash,
                        0.0f
                ));
                overlay.add(highlight);
            }

            if (showLabels) {
                Rectangle2D.Double b = src.getFloatBounds();
                String text = (i + 1) + " " + cat.resolveDisplayName(locale);
                TextRoi tr = new TextRoi(b.x, Math.max(0.0, b.y - 12.0), text, labelFont);
                tr.setStrokeColor(Color.WHITE);
                tr.setFillColor(new Color(0, 0, 0, 140));
                tr.setAntialiased(true);
                overlay.add(tr);
            }
        }

        if (marqueeBox != null && (marqueeBox.width > 0.0 || marqueeBox.height > 0.0)) {
            double mx = marqueeBox.x;
            double my = marqueeBox.y;
            double mw = Math.max(1.0, marqueeBox.width);
            double mh = Math.max(1.0, marqueeBox.height);
            Roi boxRoi = new Roi(mx, my, mw, mh);
            if (containMode) {
                boxRoi.setFillColor(MARQUEE_CONTAIN_FILL);
                boxRoi.setStrokeColor(MARQUEE_CONTAIN_STROKE);
                boxRoi.setStrokeWidth(1.5f);
            } else {
                boxRoi.setFillColor(MARQUEE_INTERSECT_FILL);
                boxRoi.setStrokeColor(MARQUEE_INTERSECT_STROKE);
                boxRoi.setStroke(new BasicStroke(
                        1.5f,
                        BasicStroke.CAP_BUTT,
                        BasicStroke.JOIN_MITER,
                        10.0f,
                        new float[]{6.0f, 4.0f},
                        0.0f
                ));
            }
            overlay.add(boxRoi);
        }

        imp.setOverlay(overlay);
        imp.updateAndDraw();
    }
}
