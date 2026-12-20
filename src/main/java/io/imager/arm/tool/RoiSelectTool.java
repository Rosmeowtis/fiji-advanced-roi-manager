package io.imager.arm.tool;

import ij.ImagePlus;
import ij.gui.ImageCanvas;
import ij.gui.Toolbar;
import ij.plugin.tool.PlugInTool;
import io.imager.arm.model.AnnotationDocument;
import io.imager.arm.model.CategoryDefinition;
import io.imager.arm.model.ManagedRoi;
import io.imager.arm.model.TaxonomyRegistry;
import io.imager.arm.render.OverlayRenderer;
import io.imager.arm.render.RoiHitTester;
import io.imager.arm.ui.AdvancedRoiManagerFrame;

import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.SwingUtilities;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.awt.event.MouseEvent;
import java.awt.geom.Rectangle2D;
import java.util.Collections;
import java.util.List;

/**
 * Dedicated ImageJ toolbar tool for clicking, dragging a marquee box, and
 * multi-selecting ROIs managed by {@link AdvancedRoiManagerFrame}.
 * Kept separate from ImageJ's rectangle/point tools so it never triggers SAMJ prompts.
 */
public class RoiSelectTool extends PlugInTool {
    public static final String TOOL_NAME = "Advanced ROI Select";
    private static final double DRAG_THRESHOLD_SCREEN_PX = 4.0;
    private static final double LINE_HIT_TOLERANCE_SCREEN_PX = 6.0;

    private static volatile RoiSelectTool installedInstance;

    private int pressScreenX;
    private int pressScreenY;
    private double pressImgX;
    private double pressImgY;
    private boolean dragging;
    private ImagePlus activePressImage;

    @Override
    public void run(String arg) {
        installedInstance = this;
        Toolbar.addPlugInTool(this);
        Toolbar.getInstance();
        selectToolInToolbar();
        if (AdvancedRoiManagerFrame.getInstanceIfOpen() == null) {
            AdvancedRoiManagerFrame.openOrFocus();
        }
    }

    public static void ensureInstalledAndSelected() {
        SwingUtilities.invokeLater(new Runnable() {
            @Override
            public void run() {
                if (installedInstance == null) {
                    RoiSelectTool tool = new RoiSelectTool();
                    installedInstance = tool;
                    Toolbar.addPlugInTool(tool);
                }
                selectToolInToolbar();
            }
        });
    }

    private static void selectToolInToolbar() {
        Toolbar tb = Toolbar.getInstance();
        if (tb != null) {
            int id = tb.getToolId(TOOL_NAME);
            if (id >= 0) {
                tb.setTool(id);
            }
        }
    }

    @Override
    public String getToolName() {
        return TOOL_NAME;
    }

    @Override
    public String getToolIcon() {
        // Dashed blue selection box with crisp white pointer arrow
        return "C07dD22D42D62D82Da2Dc2D24D26D28D2aD2cDc4Dc6Dc8DcaD4cD6cD8cDac"
                + "CfffL666dL66bcL66aaC000L666cL66b9";
    }

    @Override
    public void mousePressed(ImagePlus imp, MouseEvent e) {
        if (imp == null || imp.getCanvas() == null) {
            return;
        }
        if (e.isPopupTrigger() || SwingUtilities.isRightMouseButton(e)) {
            showContextMenu(imp, e);
            e.consume();
            return;
        }
        ImageCanvas canvas = imp.getCanvas();
        pressScreenX = e.getX();
        pressScreenY = e.getY();
        pressImgX = canvas.offScreenXD(pressScreenX);
        pressImgY = canvas.offScreenYD(pressScreenY);
        dragging = false;
        activePressImage = imp;
        e.consume();
    }

    @Override
    public void mouseDragged(ImagePlus imp, MouseEvent e) {
        if (imp == null || imp != activePressImage || imp.getCanvas() == null) {
            return;
        }
        double dist = Math.hypot(e.getX() - pressScreenX, e.getY() - pressScreenY);
        if (dist >= DRAG_THRESHOLD_SCREEN_PX) {
            dragging = true;
        }
        if (!dragging) {
            e.consume();
            return;
        }
        AdvancedRoiManagerFrame frame = AdvancedRoiManagerFrame.getInstanceIfOpen();
        if (frame == null) {
            e.consume();
            return;
        }
        AnnotationDocument doc = frame.getDocumentFor(imp, false);
        if (doc == null) {
            e.consume();
            return;
        }
        ImageCanvas canvas = imp.getCanvas();
        double curImgX = canvas.offScreenXD(e.getX());
        double curImgY = canvas.offScreenYD(e.getY());
        Rectangle2D.Double box = normalizedBox(pressImgX, pressImgY, curImgX, curImgY);
        boolean containMode = resolveContainMode(doc.getMarqueeMode(), pressImgX, curImgX);
        OverlayRenderer.render(imp, doc, frame.getRegistry(), box, containMode);
        e.consume();
    }

    @Override
    public void mouseReleased(ImagePlus imp, MouseEvent e) {
        if (imp == null || imp.getCanvas() == null) {
            activePressImage = null;
            dragging = false;
            return;
        }
        if (e.isPopupTrigger()) {
            showContextMenu(imp, e);
            activePressImage = null;
            dragging = false;
            e.consume();
            return;
        }
        if (imp != activePressImage) {
            return;
        }
        AdvancedRoiManagerFrame frame = AdvancedRoiManagerFrame.getInstanceIfOpen();
        if (frame == null) {
            activePressImage = null;
            dragging = false;
            return;
        }
        AnnotationDocument doc = frame.getDocumentFor(imp, true);
        TaxonomyRegistry registry = frame.getRegistry();
        ImageCanvas canvas = imp.getCanvas();

        boolean isShift = e.isShiftDown();
        boolean isCtrl = e.isControlDown() || e.isMetaDown();

        if (!dragging) {
            double mag = Math.max(0.05, canvas.getMagnification());
            double tolImgPx = Math.max(2.0, LINE_HIT_TOLERANCE_SCREEN_PX / mag);
            ManagedRoi hit = RoiHitTester.hitTestPoint(doc, registry, pressImgX, pressImgY, tolImgPx);
            if (hit == null) {
                if (!isShift && !isCtrl) {
                    doc.clearSelection();
                }
            } else if (isCtrl) {
                doc.toggleSelection(Collections.singletonList(hit.getUid()));
            } else if (isShift) {
                doc.addToSelection(Collections.singletonList(hit.getUid()));
            } else {
                doc.selectOnly(Collections.singletonList(hit.getUid()));
            }
        } else {
            double curImgX = canvas.offScreenXD(e.getX());
            double curImgY = canvas.offScreenYD(e.getY());
            Rectangle2D.Double box = normalizedBox(pressImgX, pressImgY, curImgX, curImgY);
            boolean containMode = resolveContainMode(doc.getMarqueeMode(), pressImgX, curImgX);
            List<String> hits = RoiHitTester.hitTestBox(doc, registry, box, containMode);
            if (isCtrl) {
                doc.toggleSelection(hits);
            } else if (isShift) {
                doc.addToSelection(hits);
            } else {
                doc.selectOnly(hits);
            }
        }

        OverlayRenderer.render(imp, doc, registry);
        activePressImage = null;
        dragging = false;
        e.consume();
    }

    private void showContextMenu(final ImagePlus imp, MouseEvent e) {
        final AdvancedRoiManagerFrame frame = AdvancedRoiManagerFrame.getInstanceIfOpen();
        if (frame == null) {
            return;
        }
        final AnnotationDocument doc = frame.getDocumentFor(imp, false);
        if (doc == null) {
            return;
        }
        final TaxonomyRegistry registry = frame.getRegistry();
        String locale = registry.getPreferredLocale();
        boolean hasSelection = !doc.getSelectedUids().isEmpty();

        JPopupMenu menu = new JPopupMenu();
        JMenu reclassifyMenu = new JMenu(isZh(locale) ? "重新分类选中项" : "Reclassify Selected");
        reclassifyMenu.setEnabled(hasSelection);
        for (final CategoryDefinition cat : registry.getAll()) {
            JMenuItem item = new JMenuItem(cat.resolveDisplayName(locale));
            item.addActionListener(new ActionListener() {
                @Override
                public void actionPerformed(ActionEvent ev) {
                    frame.reclassifySelected(imp, cat.getId());
                }
            });
            reclassifyMenu.add(item);
        }
        menu.add(reclassifyMenu);

        JMenuItem measureItem = new JMenuItem(isZh(locale) ? "测量选中项并显示结果表" : "Measure Selected to ResultsTable");
        measureItem.setEnabled(hasSelection);
        measureItem.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent ev) {
                frame.measureSelectedToResultsTable(imp);
            }
        });
        menu.add(measureItem);

        JMenuItem deleteItem = new JMenuItem(isZh(locale) ? "删除选中项" : "Delete Selected");
        deleteItem.setEnabled(hasSelection);
        deleteItem.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent ev) {
                frame.deleteSelected(imp);
            }
        });
        menu.add(deleteItem);

        menu.addSeparator();
        JMenuItem clearItem = new JMenuItem(isZh(locale) ? "清空选择" : "Clear Selection");
        clearItem.setEnabled(hasSelection);
        clearItem.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent ev) {
                doc.clearSelection();
            }
        });
        menu.add(clearItem);

        menu.show(e.getComponent(), e.getX(), e.getY());
    }

    private static Rectangle2D.Double normalizedBox(double x1, double y1, double x2, double y2) {
        double minX = Math.min(x1, x2);
        double minY = Math.min(y1, y2);
        return new Rectangle2D.Double(minX, minY, Math.abs(x2 - x1), Math.abs(y2 - y1));
    }

    private static boolean resolveContainMode(AnnotationDocument.MarqueeMode mode, double startX, double endX) {
        if (mode == AnnotationDocument.MarqueeMode.CONTAIN) {
            return true;
        }
        if (mode == AnnotationDocument.MarqueeMode.INTERSECT) {
            return false;
        }
        return endX >= startX;
    }

    private static boolean isZh(String locale) {
        return locale != null && locale.toLowerCase().startsWith("zh");
    }
}
