package io.imager.arm.ui;

import ij.IJ;
import ij.Macro;
import ij.ImageListener;
import ij.ImagePlus;
import ij.WindowManager;
import ij.gui.Roi;
import ij.measure.Calibration;
import ij.plugin.frame.RoiManager;
import io.imager.arm.bridge.AdvancedRoiBridge;
import io.imager.arm.color.DistinctColorPalette;
import io.imager.arm.io.SidecarStorage;
import io.imager.arm.measure.CategorySummaryStats;
import io.imager.arm.measure.CsvExporter;
import io.imager.arm.measure.DiameterMetric;
import io.imager.arm.measure.ImageJMeasurementService;
import io.imager.arm.measure.MeasurementService;
import io.imager.arm.measure.ParticleMeasurement;
import io.imager.arm.model.AnnotationDocument;
import io.imager.arm.model.CategoryDefinition;
import io.imager.arm.model.ManagedRoi;
import io.imager.arm.model.TaxonomyRegistry;
import io.imager.arm.render.OverlayRenderer;
import io.imager.arm.tool.RoiSelectTool;

import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JScrollPane;
import javax.swing.JSlider;
import javax.swing.JSpinner;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JToggleButton;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.event.ChangeEvent;
import javax.swing.event.ChangeListener;
import javax.swing.event.ListSelectionEvent;
import javax.swing.event.ListSelectionListener;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.awt.event.KeyEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Main Swing frame for the multi-class UUID + i18n Advanced ROI Manager.
 */
public class AdvancedRoiManagerFrame extends JFrame implements ImageListener, AdvancedRoiBridge.BridgeHandler {
    private static final long serialVersionUID = 1L;
    private static volatile AdvancedRoiManagerFrame instance;

    private final TaxonomyRegistry registry;
    private final Map<ImagePlus, AnnotationDocument> documents = new IdentityHashMap<ImagePlus, AnnotationDocument>();
    private ImagePlus activeImage;
    private boolean syncingSelection = false;
    private boolean updatingControls = false;

    private final JLabel imageTitleLabel = new JLabel("No image open");
    private final JLabel calibrationBadge = new JLabel("Uncalibrated (px)");
    private final JComboBox<String> localeCombo = new JComboBox<String>(new String[]{"zh-CN", "en"});
    private final JCheckBox autoLoadCheck = new JCheckBox("Auto-Load Sidecar", true);

    private final JPanel categoryListPanel = new JPanel();
    private final JSlider opacitySlider = new JSlider(0, 80, 25);
    private final JLabel opacityValueLabel = new JLabel("25%");
    private final JSpinner strokeSpinner = new JSpinner(new SpinnerNumberModel(2.0, 1.0, 8.0, 0.5));
    private final JCheckBox labelsCheck = new JCheckBox("Labels", false);
    private final JComboBox<AnnotationDocument.MarqueeMode> marqueeCombo =
            new JComboBox<AnnotationDocument.MarqueeMode>(AnnotationDocument.MarqueeMode.values());
    private final JComboBox<DiameterMetric> metricCombo =
            new JComboBox<DiameterMetric>(DiameterMetric.values());

    private final DefaultTableModel roiTableModel = new DefaultTableModel(
            new String[]{"#", "Name", "Category", "Type", "Source", "UID"}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };
    private final JTable roiTable = new JTable(roiTableModel);

    private final DefaultTableModel statsTableModel = new DefaultTableModel(
            new String[]{"Category", "N", "%", "Mean", "D50", "D90"}, 0) {
        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    };
    private final JTable statsTable = new JTable(statsTableModel);
    private final JLabel statusLabel = new JLabel("Ready");

    private final Timer focusPollTimer;
    private final List<String> tableUidIndex = new ArrayList<String>();
    private List<ParticleMeasurement> latestMeasurements = Collections.emptyList();
    private List<CategorySummaryStats> latestSummary = Collections.emptyList();

    private AdvancedRoiManagerFrame() {
        super("Advanced ROI Manager (SEM Multi-Class)");
        this.registry = new TaxonomyRegistry();
        this.registry.loadOrInitDefaults();
        this.registry.addChangeListener(new Runnable() {
            @Override
            public void run() {
                SwingUtilities.invokeLater(new Runnable() {
                    @Override
                    public void run() {
                        rebuildCategoryPanel();
                        refreshAllViews();
                    }
                });
            }
        });

        buildUi();
        installKeyBindings();
        ImagePlus.addImageListener(this);
        AdvancedRoiBridge.setHandler(this);

        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                focusPollTimer.stop();
                ImagePlus.removeImageListener(AdvancedRoiManagerFrame.this);
                if (AdvancedRoiBridge.getHandler() == AdvancedRoiManagerFrame.this) {
                    AdvancedRoiBridge.setHandler(null);
                }
                instance = null;
            }
        });

        focusPollTimer = new Timer(450, new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                ImagePlus current = WindowManager.getCurrentImage();
                if (current != null && current != activeImage) {
                    switchActiveImage(current);
                } else if (activeImage != null) {
                    updateCalibrationBadge(activeImage);
                }
            }
        });
        focusPollTimer.start();

        setSize(900, 680);
        setMinimumSize(new Dimension(760, 520));
        setLocationByPlatform(true);

        ImagePlus initial = WindowManager.getCurrentImage();
        if (initial != null) {
            switchActiveImage(initial);
        } else {
            rebuildCategoryPanel();
        }
    }

    public static AdvancedRoiManagerFrame getInstanceIfOpen() {
        return instance;
    }

    public static void openOrFocus() {
        SwingUtilities.invokeLater(new Runnable() {
            @Override
            public void run() {
                if (instance == null) {
                    instance = new AdvancedRoiManagerFrame();
                }
                instance.setVisible(true);
                instance.toFront();
                instance.requestFocus();
                ImagePlus cur = WindowManager.getCurrentImage();
                if (cur != null) {
                    instance.switchActiveImage(cur);
                }
            }
        });
    }

    public TaxonomyRegistry getRegistry() {
        return registry;
    }

    public AnnotationDocument getDocumentFor(ImagePlus imp, boolean createIfMissing) {
        if (imp == null) {
            return null;
        }
        AnnotationDocument doc = documents.get(imp);
        if (doc == null && createIfMissing) {
            doc = new AnnotationDocument(registry.getDefaultCategory().getId());
            final ImagePlus boundImage = imp;
            final AnnotationDocument boundDoc = doc;
            doc.addChangeListener(new Runnable() {
                @Override
                public void run() {
                    SwingUtilities.invokeLater(new Runnable() {
                        @Override
                        public void run() {
                            if (boundImage == activeImage) {
                                refreshAllViews();
                            } else {
                                OverlayRenderer.render(boundImage, boundDoc, registry);
                            }
                        }
                    });
                }
            });
            documents.put(imp, doc);
        }
        return doc;
    }

    private void buildUi() {
        setLayout(new BorderLayout(6, 6));

        // TOP: image info + calibration + locale + select tool
        JPanel topBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        topBar.setBorder(BorderFactory.createMatteBorder(0, 0, 1, 0, new Color(210, 210, 210)));
        imageTitleLabel.setFont(imageTitleLabel.getFont().deriveFont(Font.BOLD));
        topBar.add(new JLabel("Image:"));
        topBar.add(imageTitleLabel);

        calibrationBadge.setOpaque(true);
        calibrationBadge.setBorder(BorderFactory.createEmptyBorder(2, 6, 2, 6));
        topBar.add(calibrationBadge);

        JButton setScaleBtn = new JButton("Set Scale...");
        setScaleBtn.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                if (activeImage != null) {
                    WindowManager.setCurrentWindow(activeImage.getWindow());
                    try {
                        IJ.run(activeImage, "Set Scale...", "");
                    } catch (RuntimeException ex) {
                        // ImageJ's GenericDialog.wasCanceled() sets Macro.abort, which IJ.run
                        // surfaces as RuntimeException(Macro.MACRO_CANCELED).
                        if (!Macro.MACRO_CANCELED.equals(ex.getMessage())) {
                            throw ex;
                        }
                        return;
                    }
                    updateCalibrationBadge(activeImage);
                    refreshAllViews();
                }
            }
        });
        topBar.add(setScaleBtn);

        JButton selectToolBtn = new JButton("Select Tool");
        selectToolBtn.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                RoiSelectTool.ensureInstalledAndSelected();
                statusLabel.setText("Active tool: " + RoiSelectTool.TOOL_NAME + " (Click / Drag L->R contain, R->L intersect)");
            }
        });
        topBar.add(selectToolBtn);

        topBar.add(new JLabel("Lang:"));
        localeCombo.setSelectedItem(registry.getPreferredLocale());
        localeCombo.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                Object sel = localeCombo.getSelectedItem();
                if (sel != null) {
                    registry.setPreferredLocale(sel.toString());
                    try {
                        registry.save();
                    } catch (IOException ignored) {
                    }
                }
            }
        });
        topBar.add(localeCombo);
        topBar.add(autoLoadCheck);

        // Render bar
        JPanel renderBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 2));
        renderBar.add(new JLabel("Opacity:"));
        opacitySlider.setPreferredSize(new Dimension(110, 24));
        opacitySlider.addChangeListener(new ChangeListener() {
            @Override
            public void stateChanged(ChangeEvent e) {
                if (updatingControls) {
                    return;
                }
                int val = opacitySlider.getValue();
                opacityValueLabel.setText(val + "%");
                AnnotationDocument doc = getDocumentFor(activeImage, false);
                if (doc != null) {
                    doc.setFillOpacityPercent(val);
                }
            }
        });
        renderBar.add(opacitySlider);
        renderBar.add(opacityValueLabel);

        renderBar.add(new JLabel("Stroke:"));
        strokeSpinner.setPreferredSize(new Dimension(60, 24));
        strokeSpinner.addChangeListener(new ChangeListener() {
            @Override
            public void stateChanged(ChangeEvent e) {
                if (updatingControls) {
                    return;
                }
                AnnotationDocument doc = getDocumentFor(activeImage, false);
                if (doc != null) {
                    doc.setStrokeWidth(((Number) strokeSpinner.getValue()).floatValue());
                }
            }
        });
        renderBar.add(strokeSpinner);

        labelsCheck.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                if (updatingControls) {
                    return;
                }
                AnnotationDocument doc = getDocumentFor(activeImage, false);
                if (doc != null) {
                    doc.setShowLabels(labelsCheck.isSelected());
                }
            }
        });
        renderBar.add(labelsCheck);

        renderBar.add(new JLabel("Box:"));
        marqueeCombo.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                if (updatingControls) {
                    return;
                }
                AnnotationDocument doc = getDocumentFor(activeImage, false);
                if (doc != null && marqueeCombo.getSelectedItem() instanceof AnnotationDocument.MarqueeMode) {
                    doc.setMarqueeMode((AnnotationDocument.MarqueeMode) marqueeCombo.getSelectedItem());
                }
            }
        });
        renderBar.add(marqueeCombo);

        renderBar.add(new JLabel("Diameter:"));
        metricCombo.setSelectedItem(DiameterMetric.MAX_FERET);
        metricCombo.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                refreshStatsOnly();
            }
        });
        renderBar.add(metricCombo);

        JPanel northWrap = new JPanel(new BorderLayout());
        northWrap.add(topBar, BorderLayout.NORTH);
        northWrap.add(renderBar, BorderLayout.SOUTH);

        // LEFT: Categories panel
        JPanel leftWrap = new JPanel(new BorderLayout(4, 4));
        leftWrap.setBorder(BorderFactory.createTitledBorder("Morphology Categories (1-9 switch, Alt+1-9 reclassify)"));
        leftWrap.setPreferredSize(new Dimension(285, 500));
        categoryListPanel.setLayout(new BoxLayout(categoryListPanel, BoxLayout.Y_AXIS));
        leftWrap.add(new JScrollPane(categoryListPanel), BorderLayout.CENTER);

        JPanel catBottom = new JPanel(new GridLayout(2, 1, 4, 4));
        JButton manageCatBtn = new JButton("Manage Categories...");
        manageCatBtn.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                CategoryEditorDialog dlg = new CategoryEditorDialog(
                        AdvancedRoiManagerFrame.this,
                        registry,
                        new CategoryEditorDialog.OnCategoryRemoved() {
                            @Override
                            public void onRemoved(String removedUuid, String fallbackUuid) {
                                for (AnnotationDocument doc : documents.values()) {
                                    doc.reassignCategory(removedUuid, fallbackUuid);
                                }
                            }
                        }
                );
                dlg.setVisible(true);
            }
        });
        JButton clearSoloBtn = new JButton("Show All");
        clearSoloBtn.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                AnnotationDocument doc = getDocumentFor(activeImage, false);
                if (doc != null) {
                    doc.setSoloCategoryUuid(null);
                }
                for (CategoryDefinition def : registry.getAll()) {
                    registry.setVisible(def.getId(), true);
                }
            }
        });
        JButton recolorBtn = new JButton("Recolor");
        recolorBtn.setToolTipText("Reassign every category to a perceptually maximally distinct color (CIEDE2000)");
        recolorBtn.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                recolorCategories();
            }
        });
        JPanel catBottomRow = new JPanel(new GridLayout(1, 2, 4, 4));
        catBottomRow.add(recolorBtn);
        catBottomRow.add(clearSoloBtn);
        catBottom.add(manageCatBtn);
        catBottom.add(catBottomRow);
        leftWrap.add(catBottom, BorderLayout.SOUTH);

        // RIGHT: Split pane with ROI table (top) + live stats (bottom)
        roiTable.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        roiTable.getColumnModel().getColumn(0).setPreferredWidth(36);
        roiTable.getColumnModel().getColumn(1).setPreferredWidth(130);
        roiTable.getColumnModel().getColumn(2).setPreferredWidth(130);
        roiTable.getColumnModel().getColumn(3).setPreferredWidth(70);
        roiTable.getColumnModel().getColumn(4).setPreferredWidth(65);
        roiTable.getColumnModel().getColumn(5).setPreferredWidth(75);
        roiTable.getSelectionModel().addListSelectionListener(new ListSelectionListener() {
            @Override
            public void valueChanged(ListSelectionEvent e) {
                if (e.getValueIsAdjusting() || syncingSelection) {
                    return;
                }
                AnnotationDocument doc = getDocumentFor(activeImage, false);
                if (doc == null) {
                    return;
                }
                int[] rows = roiTable.getSelectedRows();
                List<String> uids = new ArrayList<String>(rows.length);
                for (int r : rows) {
                    int modelRow = roiTable.convertRowIndexToModel(r);
                    if (modelRow >= 0 && modelRow < tableUidIndex.size()) {
                        uids.add(tableUidIndex.get(modelRow));
                    }
                }
                syncingSelection = true;
                try {
                    doc.selectOnly(uids);
                } finally {
                    syncingSelection = false;
                }
            }
        });

        JPanel roiActionBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        JButton addCurBtn = new JButton("Add Current ROI [T]");
        addCurBtn.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                addActiveImageRoi();
            }
        });
        JButton reclassBtn = new JButton("Apply Active Cat");
        reclassBtn.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                AnnotationDocument doc = getDocumentFor(activeImage, false);
                if (doc != null && doc.getActiveCategoryUuid() != null) {
                    reclassifySelected(activeImage, doc.getActiveCategoryUuid());
                }
            }
        });
        JButton delBtn = new JButton("Delete");
        delBtn.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                deleteSelected(activeImage);
            }
        });
        JButton undoBtn = new JButton("Undo");
        undoBtn.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                AnnotationDocument doc = getDocumentFor(activeImage, false);
                if (doc != null) {
                    doc.undo();
                }
            }
        });
        JButton redoBtn = new JButton("Redo");
        redoBtn.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                AnnotationDocument doc = getDocumentFor(activeImage, false);
                if (doc != null) {
                    doc.redo();
                }
            }
        });
        JButton fromIjBtn = new JButton("From IJ RoiMgr");
        fromIjBtn.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                importFromVanillaRoiManager();
            }
        });
        JButton toIjBtn = new JButton("To IJ RoiMgr");
        toIjBtn.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                exportToVanillaRoiManager();
            }
        });
        roiActionBar.add(addCurBtn);
        roiActionBar.add(reclassBtn);
        roiActionBar.add(delBtn);
        roiActionBar.add(undoBtn);
        roiActionBar.add(redoBtn);
        roiActionBar.add(fromIjBtn);
        roiActionBar.add(toIjBtn);

        JPanel roiPanel = new JPanel(new BorderLayout(4, 4));
        roiPanel.setBorder(BorderFactory.createTitledBorder("ROIs"));
        roiPanel.add(new JScrollPane(roiTable), BorderLayout.CENTER);
        roiPanel.add(roiActionBar, BorderLayout.SOUTH);

        JPanel statsPanel = new JPanel(new BorderLayout(4, 4));
        statsPanel.setBorder(BorderFactory.createTitledBorder("Live Per-Category Statistics"));
        statsPanel.add(new JScrollPane(statsTable), BorderLayout.CENTER);

        JPanel ioBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        JButton saveBtn = new JButton("Save Sidecar [Ctrl+S]");
        saveBtn.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                saveSidecar(false);
            }
        });
        JButton loadBtn = new JButton("Load Sidecar");
        loadBtn.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                loadSidecarManual();
            }
        });
        JButton exportCsvBtn = new JButton("Export CSV...");
        exportCsvBtn.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                exportCsv(false);
            }
        });
        JButton exportSplitBtn = new JButton("Export Split CSV...");
        exportSplitBtn.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                exportCsv(true);
            }
        });
        JButton rtBtn = new JButton("To ResultsTable");
        rtBtn.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                if (activeImage == null) {
                    return;
                }
                refreshStatsOnly();
                CsvExporter.populateResultsTable(withImageJMeasurements(activeImage, latestMeasurements), activeImage.getTitle() + " - Particles");
            }
        });
        ioBar.add(saveBtn);
        ioBar.add(loadBtn);
        ioBar.add(exportCsvBtn);
        ioBar.add(exportSplitBtn);
        ioBar.add(rtBtn);
        statsPanel.add(ioBar, BorderLayout.SOUTH);

        JSplitPane rightSplit = new JSplitPane(JSplitPane.VERTICAL_SPLIT, roiPanel, statsPanel);
        rightSplit.setResizeWeight(0.62);

        JPanel statusBar = new JPanel(new BorderLayout());
        statusBar.setBorder(BorderFactory.createEmptyBorder(2, 8, 2, 8));
        statusBar.add(statusLabel, BorderLayout.WEST);

        add(northWrap, BorderLayout.NORTH);
        add(leftWrap, BorderLayout.WEST);
        add(rightSplit, BorderLayout.CENTER);
        add(statusBar, BorderLayout.SOUTH);
    }

    private void installKeyBindings() {
        JComponent root = getRootPane();
        for (int digit = 0; digit <= 9; digit++) {
            final int d = digit;
            bindKey(root, KeyStroke.getKeyStroke(KeyEvent.VK_0 + digit, 0), "cat_" + d, new Runnable() {
                @Override
                public void run() {
                    CategoryDefinition cat = registry.getByShortcut(d);
                    AnnotationDocument doc = getDocumentFor(activeImage, false);
                    if (cat != null && doc != null) {
                        doc.setActiveCategoryUuid(cat.getId());
                        rebuildCategoryPanel();
                    }
                }
            });
            bindKey(root, KeyStroke.getKeyStroke(KeyEvent.VK_0 + digit, KeyEvent.ALT_DOWN_MASK), "reclass_" + d, new Runnable() {
                @Override
                public void run() {
                    CategoryDefinition cat = registry.getByShortcut(d);
                    if (cat != null && activeImage != null) {
                        reclassifySelected(activeImage, cat.getId());
                    }
                }
            });
        }
        bindKey(root, KeyStroke.getKeyStroke(KeyEvent.VK_T, 0), "add_roi", new Runnable() {
            @Override
            public void run() {
                addActiveImageRoi();
            }
        });
        bindKey(root, KeyStroke.getKeyStroke(KeyEvent.VK_DELETE, 0), "del_roi", new Runnable() {
            @Override
            public void run() {
                deleteSelected(activeImage);
            }
        });
        bindKey(root, KeyStroke.getKeyStroke(KeyEvent.VK_A, KeyEvent.CTRL_DOWN_MASK), "select_all", new Runnable() {
            @Override
            public void run() {
                AnnotationDocument doc = getDocumentFor(activeImage, false);
                if (doc != null) {
                    doc.selectAllVisible(registry);
                }
            }
        });
        bindKey(root, KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0), "clear_sel", new Runnable() {
            @Override
            public void run() {
                AnnotationDocument doc = getDocumentFor(activeImage, false);
                if (doc != null) {
                    doc.clearSelection();
                }
            }
        });
        bindKey(root, KeyStroke.getKeyStroke(KeyEvent.VK_Z, KeyEvent.CTRL_DOWN_MASK), "undo", new Runnable() {
            @Override
            public void run() {
                AnnotationDocument doc = getDocumentFor(activeImage, false);
                if (doc != null) {
                    doc.undo();
                }
            }
        });
        bindKey(root, KeyStroke.getKeyStroke(KeyEvent.VK_Y, KeyEvent.CTRL_DOWN_MASK), "redo", new Runnable() {
            @Override
            public void run() {
                AnnotationDocument doc = getDocumentFor(activeImage, false);
                if (doc != null) {
                    doc.redo();
                }
            }
        });
        bindKey(root, KeyStroke.getKeyStroke(KeyEvent.VK_S, KeyEvent.CTRL_DOWN_MASK), "save", new Runnable() {
            @Override
            public void run() {
                saveSidecar(false);
            }
        });
    }

    private void bindKey(JComponent comp, KeyStroke ks, String name, final Runnable action) {
        comp.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW).put(ks, name);
        comp.getActionMap().put(name, new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                action.run();
            }
        });
    }

    private void switchActiveImage(ImagePlus imp) {
        if (imp == null) {
            return;
        }
        boolean isNewDoc = !documents.containsKey(imp);
        activeImage = imp;
        AnnotationDocument doc = getDocumentFor(imp, true);
        if (doc.getActiveCategoryUuid() == null || registry.getById(doc.getActiveCategoryUuid()) == null) {
            doc.setActiveCategoryUuid(registry.getDefaultCategory().getId());
        }

        imageTitleLabel.setText(imp.getTitle());
        updateCalibrationBadge(imp);
        syncControlsFromDoc(doc);

        if (isNewDoc && autoLoadCheck.isSelected()) {
            tryAutoLoadSidecar(imp, doc);
        }

        rebuildCategoryPanel();
        refreshAllViews();
    }

    private void tryAutoLoadSidecar(ImagePlus imp, AnnotationDocument doc) {
        File zipFile = SidecarStorage.resolveZipFile(imp);
        File jsonFile = SidecarStorage.resolveJsonFile(imp);
        if ((zipFile != null && zipFile.isFile()) || (jsonFile != null && jsonFile.isFile())) {
            try {
                SidecarStorage.LoadResult lr = SidecarStorage.load(zipFile, jsonFile, registry);
                applyLoadedSidecar(doc, lr, true);
                statusLabel.setText("Auto-loaded " + lr.rois.size() + " ROIs from sidecar.");
            } catch (IOException ex) {
                statusLabel.setText("Auto-load failed: " + ex.getMessage());
            }
        }
    }

    private void applyLoadedSidecar(AnnotationDocument doc, SidecarStorage.LoadResult lr, boolean quietMerge) {
        if (lr.metadata != null && lr.metadata.renderSettings != null) {
            SidecarStorage.RenderSettingsSnapshot rs = lr.metadata.renderSettings;
            doc.setFillOpacityPercent(rs.fillOpacityPercent);
            doc.setStrokeWidth(rs.strokeWidth);
            doc.setShowLabels(rs.showLabels);
            try {
                doc.setMarqueeMode(AnnotationDocument.MarqueeMode.valueOf(rs.marqueeMode));
            } catch (Exception ignored) {
            }
            syncControlsFromDoc(doc);
        }
        doc.replaceAll(lr.rois);
        if (!lr.newlyDiscoveredCategories.isEmpty()) {
            try {
                registry.save();
            } catch (IOException ignored) {
            }
            if (!quietMerge) {
                JOptionPane.showMessageDialog(this,
                        "Imported " + lr.newlyDiscoveredCategories.size()
                                + " new morphology categories from sidecar JSON.",
                        "New Categories Merged", JOptionPane.INFORMATION_MESSAGE);
            }
        }
    }

    private void syncControlsFromDoc(AnnotationDocument doc) {
        updatingControls = true;
        try {
            opacitySlider.setValue(doc.getFillOpacityPercent());
            opacityValueLabel.setText(doc.getFillOpacityPercent() + "%");
            strokeSpinner.setValue((double) doc.getStrokeWidth());
            labelsCheck.setSelected(doc.isShowLabels());
            marqueeCombo.setSelectedItem(doc.getMarqueeMode());
        } finally {
            updatingControls = false;
        }
    }

    private void updateCalibrationBadge(ImagePlus imp) {
        Calibration cal = imp.getCalibration();
        if (MeasurementService.isCalibrated(imp)) {
            calibrationBadge.setText(String.format(Locale.ROOT, "%.5g %s/px", cal.pixelWidth, MeasurementService.safeUnit(cal)));
            calibrationBadge.setBackground(new Color(0xDC, 0xFC, 0xE7));
            calibrationBadge.setForeground(new Color(0x16, 0x65, 0x34));
        } else {
            calibrationBadge.setText("Uncalibrated (px)");
            calibrationBadge.setBackground(new Color(0xFE, 0xF3, 0xC7));
            calibrationBadge.setForeground(new Color(0x92, 0x40, 0x0E));
        }
    }

    private void recolorCategories() {
        int count = registry.getAll().size();
        if (count == 0) {
            return;
        }
        DistinctColorPalette.Palette palette = registry.recolorAllCategories();
        try {
            registry.save();
        } catch (IOException ex) {
            statusLabel.setText("Recolored " + count + " categories, but saving taxonomy failed: " + ex.getMessage());
            return;
        }
        statusLabel.setText(String.format(Locale.ROOT,
                "Recolored %d categories (min pairwise deltaE00 = %.1f, mean = %.1f).",
                count, palette.getMinDeltaE00(), palette.getMeanDeltaE00()));
    }

    private void rebuildCategoryPanel() {
        categoryListPanel.removeAll();
        final AnnotationDocument doc = getDocumentFor(activeImage, false);
        String activeCatUuid = doc != null ? doc.getActiveCategoryUuid() : registry.getDefaultCategory().getId();
        String soloUuid = doc != null ? doc.getSoloCategoryUuid() : null;
        String locale = registry.getPreferredLocale();

        ButtonGroup group = new ButtonGroup();
        for (final CategoryDefinition cat : registry.getAll()) {
            JPanel row = new JPanel(new BorderLayout(4, 2));
            row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 34));
            row.setBorder(BorderFactory.createEmptyBorder(2, 4, 2, 4));

            JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
            final JCheckBox visBox = new JCheckBox();
            visBox.setSelected(cat.isVisible());
            visBox.setToolTipText("Show/Hide category");
            visBox.addActionListener(new ActionListener() {
                @Override
                public void actionPerformed(ActionEvent e) {
                    registry.setVisible(cat.getId(), visBox.isSelected());
                }
            });

            JLabel swatch = new JLabel("  ");
            swatch.setOpaque(true);
            swatch.setBackground(cat.getStrokeColor());
            swatch.setPreferredSize(new Dimension(14, 14));
            swatch.setBorder(BorderFactory.createLineBorder(Color.DARK_GRAY));

            String shortcutPrefix = cat.getShortcutDigit() >= 0 ? ("[" + cat.getShortcutDigit() + "] ") : "";
            int count = doc != null ? doc.countByCategory(cat.getId()) : 0;
            JRadioButton radio = new JRadioButton(shortcutPrefix + cat.resolveDisplayName(locale) + " (" + count + ")");
            radio.setSelected(cat.getId().equals(activeCatUuid));
            radio.addActionListener(new ActionListener() {
                @Override
                public void actionPerformed(ActionEvent e) {
                    AnnotationDocument d = getDocumentFor(activeImage, false);
                    if (d != null) {
                        d.setActiveCategoryUuid(cat.getId());
                    }
                }
            });
            group.add(radio);

            left.add(visBox);
            left.add(swatch);
            left.add(radio);

            final JToggleButton soloBtn = new JToggleButton("S");
            soloBtn.setToolTipText("Solo this category");
            soloBtn.setMargin(new java.awt.Insets(1, 5, 1, 5));
            soloBtn.setSelected(cat.getId().equals(soloUuid));
            soloBtn.addActionListener(new ActionListener() {
                @Override
                public void actionPerformed(ActionEvent e) {
                    AnnotationDocument d = getDocumentFor(activeImage, false);
                    if (d != null) {
                        d.setSoloCategoryUuid(soloBtn.isSelected() ? cat.getId() : null);
                        rebuildCategoryPanel();
                    }
                }
            });

            row.add(left, BorderLayout.CENTER);
            row.add(soloBtn, BorderLayout.EAST);
            categoryListPanel.add(row);
        }
        categoryListPanel.add(Box.createVerticalGlue());
        categoryListPanel.revalidate();
        categoryListPanel.repaint();
    }

    private void refreshAllViews() {
        AnnotationDocument doc = getDocumentFor(activeImage, false);
        if (activeImage == null || doc == null) {
            return;
        }
        rebuildCategoryPanel();
        rebuildRoiTable(doc);
        refreshStatsOnly();
        OverlayRenderer.render(activeImage, doc, registry);
    }

    private void rebuildRoiTable(AnnotationDocument doc) {
        syncingSelection = true;
        try {
            roiTableModel.setRowCount(0);
            tableUidIndex.clear();
            String locale = registry.getPreferredLocale();
            List<ManagedRoi> rois = doc.getRois();
            Set<String> selected = doc.getSelectedUids();
            List<Integer> selectedRowIndices = new ArrayList<Integer>();

            for (int i = 0; i < rois.size(); i++) {
                ManagedRoi mr = rois.get(i);
                CategoryDefinition cat = registry.getById(mr.getCategoryUuid());
                String catName = cat != null ? cat.resolveDisplayName(locale) : mr.getCategoryUuid();
                String shortUid = mr.getUid().length() >= 8 ? mr.getUid().substring(0, 8) : mr.getUid();
                roiTableModel.addRow(new Object[]{
                        i + 1,
                        mr.getName(),
                        catName,
                        mr.getRoiTypeLabel(),
                        mr.getSource(),
                        shortUid
                });
                tableUidIndex.add(mr.getUid());
                if (selected.contains(mr.getUid())) {
                    selectedRowIndices.add(i);
                }
            }
            roiTable.clearSelection();
            for (int idx : selectedRowIndices) {
                roiTable.addRowSelectionInterval(idx, idx);
            }
        } finally {
            syncingSelection = false;
        }
    }

    private void refreshStatsOnly() {
        AnnotationDocument doc = getDocumentFor(activeImage, false);
        if (activeImage == null || doc == null) {
            statsTableModel.setRowCount(0);
            return;
        }
        DiameterMetric metric = (DiameterMetric) metricCombo.getSelectedItem();
        if (metric == null) {
            metric = DiameterMetric.MAX_FERET;
        }
        latestMeasurements = MeasurementService.measureAll(activeImage, doc, registry, metric, registry.getPreferredLocale());
        latestSummary = CategorySummaryStats.summarize(latestMeasurements, registry, registry.getPreferredLocale());
        statsTableModel.setRowCount(0);
        for (CategorySummaryStats row : latestSummary) {
            statsTableModel.addRow(new Object[]{
                    row.categoryName,
                    row.count,
                    formatNum(row.countPercent, 1) + "%",
                    formatNum(row.mean, 3),
                    formatNum(row.d50, 3),
                    formatNum(row.d90, 3)
            });
        }
    }

    private static String formatNum(double v, int digits) {
        if (!Double.isFinite(v)) {
            return "-";
        }
        return String.format(Locale.ROOT, "%." + digits + "f", v);
    }

    private void addActiveImageRoi() {
        if (activeImage == null) {
            return;
        }
        Roi cur = activeImage.getRoi();
        if (cur == null) {
            statusLabel.setText("No active ROI on image.");
            return;
        }
        AnnotationDocument doc = getDocumentFor(activeImage, true);
        String activeCatUuid = doc.getActiveCategoryUuid() != null
                ? doc.getActiveCategoryUuid()
                : registry.getDefaultCategory().getId();
        Roi copy = (Roi) cur.clone();
        String src = copy.isLine() ? "line" : "manual";
        ManagedRoi mr = ManagedRoi.fromRoi(copy, activeCatUuid, src);
        mr.setName(doc.nextAutoName(copy.isLine() ? "line" : "roi"));
        mr.syncMetadataToRoi(registry.getById(activeCatUuid));
        doc.addRoi(mr);
        activeImage.deleteRoi();
        statusLabel.setText("Added " + mr.getName());
    }

    public void reclassifySelected(ImagePlus imp, String categoryUuid) {
        AnnotationDocument doc = getDocumentFor(imp, false);
        if (doc == null || categoryUuid == null) {
            return;
        }
        Set<String> selected = doc.getSelectedUids();
        if (selected.isEmpty()) {
            return;
        }
        doc.reclassify(selected, categoryUuid);
        CategoryDefinition cat = registry.getById(categoryUuid);
        if (cat != null) {
            for (String uid : selected) {
                ManagedRoi mr = doc.getByUid(uid);
                if (mr != null) {
                    mr.syncMetadataToRoi(cat);
                }
            }
            statusLabel.setText("Reclassified " + selected.size() + " ROIs -> "
                    + cat.resolveDisplayName(registry.getPreferredLocale()));
        }
    }

    public void deleteSelected(ImagePlus imp) {
        AnnotationDocument doc = getDocumentFor(imp, false);
        if (doc == null) {
            return;
        }
        Set<String> selected = doc.getSelectedUids();
        if (selected.isEmpty()) {
            return;
        }
        int n = doc.removeByUids(selected).size();
        statusLabel.setText("Deleted " + n + " ROIs.");
    }

    public void measureSelectedToResultsTable(ImagePlus imp) {
        AnnotationDocument doc = getDocumentFor(imp, false);
        if (imp == null || doc == null) {
            return;
        }
        Set<String> selected = new HashSet<String>(doc.getSelectedUids());
        if (selected.isEmpty()) {
            return;
        }
        refreshStatsOnly();
        List<ParticleMeasurement> filtered = new ArrayList<ParticleMeasurement>();
        for (ParticleMeasurement pm : latestMeasurements) {
            if (selected.contains(pm.roiUid)) {
                filtered.add(pm);
            }
        }
        CsvExporter.populateResultsTable(withImageJMeasurements(imp, filtered), imp.getTitle() + " - Selected Particles");
    }

    private void importFromVanillaRoiManager() {
        if (activeImage == null) {
            return;
        }
        RoiManager rm = RoiManager.getInstance();
        if (rm == null || rm.getCount() == 0) {
            statusLabel.setText("ImageJ RoiManager is empty.");
            return;
        }
        AnnotationDocument doc = getDocumentFor(activeImage, true);
        String activeCatUuid = doc.getActiveCategoryUuid() != null
                ? doc.getActiveCategoryUuid()
                : registry.getDefaultCategory().getId();
        List<ManagedRoi> toAdd = new ArrayList<ManagedRoi>();
        for (Roi r : rm.getRoisAsArray()) {
            Roi clone = (Roi) r.clone();
            ManagedRoi mr = ManagedRoi.fromRoi(clone, activeCatUuid, clone.isLine() ? "line" : "manual");
            mr.syncMetadataToRoi(registry.getById(mr.getCategoryUuid()));
            toAdd.add(mr);
        }
        doc.addRois(toAdd);
        statusLabel.setText("Imported " + toAdd.size() + " ROIs from ImageJ RoiManager.");
    }

    private void exportToVanillaRoiManager() {
        AnnotationDocument doc = getDocumentFor(activeImage, false);
        if (doc == null) {
            return;
        }
        RoiManager rm = RoiManager.getRoiManager();
        rm.reset();
        for (ManagedRoi mr : doc.getRois()) {
            Roi clone = (Roi) mr.getRoi().clone();
            mr.syncMetadataToRoi(registry.getById(mr.getCategoryUuid()));
            rm.addRoi(clone);
        }
        statusLabel.setText("Copied " + doc.size() + " ROIs to ImageJ RoiManager.");
    }

    private void saveSidecar(boolean choosePath) {
        if (activeImage == null) {
            return;
        }
        AnnotationDocument doc = getDocumentFor(activeImage, true);
        File zipFile = SidecarStorage.resolveZipFile(activeImage);
        File jsonFile = SidecarStorage.resolveJsonFile(activeImage);
        if (choosePath || zipFile == null || jsonFile == null) {
            JFileChooser fc = new JFileChooser();
            fc.setSelectedFile(new File(SidecarStorage.getImageStem(activeImage) + SidecarStorage.ZIP_SUFFIX));
            if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
                return;
            }
            File chosen = fc.getSelectedFile();
            String base = chosen.getName();
            if (base.endsWith(SidecarStorage.ZIP_SUFFIX)) {
                base = base.substring(0, base.length() - SidecarStorage.ZIP_SUFFIX.length());
            } else if (base.endsWith(".zip")) {
                base = base.substring(0, base.length() - 4);
            }
            zipFile = new File(chosen.getParentFile(), base + SidecarStorage.ZIP_SUFFIX);
            jsonFile = new File(chosen.getParentFile(), base + SidecarStorage.JSON_SUFFIX);
        }
        try {
            SidecarStorage.save(activeImage, doc, registry, zipFile, jsonFile);
            statusLabel.setText("Saved sidecar: " + zipFile.getName() + " + " + jsonFile.getName());
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(this, "Save failed: " + ex.getMessage(), "Error", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void loadSidecarManual() {
        if (activeImage == null) {
            return;
        }
        JFileChooser fc = new JFileChooser();
        File defZip = SidecarStorage.resolveZipFile(activeImage);
        if (defZip != null && defZip.getParentFile() != null) {
            fc.setCurrentDirectory(defZip.getParentFile());
            if (defZip.isFile()) {
                fc.setSelectedFile(defZip);
            }
        }
        if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        File chosen = fc.getSelectedFile();
        String name = chosen.getName();
        File zipFile = chosen;
        File jsonFile;
        if (name.endsWith(SidecarStorage.JSON_SUFFIX)) {
            String base = name.substring(0, name.length() - SidecarStorage.JSON_SUFFIX.length());
            jsonFile = chosen;
            zipFile = new File(chosen.getParentFile(), base + SidecarStorage.ZIP_SUFFIX);
        } else if (name.endsWith(SidecarStorage.ZIP_SUFFIX)) {
            String base = name.substring(0, name.length() - SidecarStorage.ZIP_SUFFIX.length());
            jsonFile = new File(chosen.getParentFile(), base + SidecarStorage.JSON_SUFFIX);
        } else {
            String base = name.endsWith(".zip") ? name.substring(0, name.length() - 4) : name;
            jsonFile = new File(chosen.getParentFile(), base + SidecarStorage.JSON_SUFFIX);
        }
        try {
            SidecarStorage.LoadResult lr = SidecarStorage.load(zipFile, jsonFile, registry);
            AnnotationDocument doc = getDocumentFor(activeImage, true);
            applyLoadedSidecar(doc, lr, false);
            statusLabel.setText("Loaded " + lr.rois.size() + " ROIs.");
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(this, "Load failed: " + ex.getMessage(), "Error", JOptionPane.ERROR_MESSAGE);
        }
    }

    private List<ParticleMeasurement> withImageJMeasurements(ImagePlus imp, List<ParticleMeasurement> rows) {
        AnnotationDocument doc = getDocumentFor(imp, false);
        return ImageJMeasurementService.enrichForExport(imp, doc, rows);
    }

    private void exportCsv(boolean splitByCategory) {
        if (activeImage == null) {
            return;
        }
        refreshStatsOnly();
        List<ParticleMeasurement> exportRows = withImageJMeasurements(activeImage, latestMeasurements);
        String stem = SidecarStorage.getImageStem(activeImage);
        JFileChooser fc = new JFileChooser();
        fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        File defZip = SidecarStorage.resolveZipFile(activeImage);
        if (defZip != null && defZip.getParentFile() != null) {
            fc.setCurrentDirectory(defZip.getParentFile());
        }
        if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        File outDir = fc.getSelectedFile();
        try {
            File particlesCsv = new File(outDir, stem + "_particles.csv");
            File summaryCsv = new File(outDir, stem + "_summary.csv");
            CsvExporter.exportParticlesCsv(particlesCsv, exportRows);
            CsvExporter.exportSummaryCsv(summaryCsv, activeImage.getTitle(), latestSummary);
            if (splitByCategory) {
                List<File> splits = CsvExporter.exportSplitByCategory(outDir, stem, exportRows);
                statusLabel.setText("Exported particles, summary, and " + splits.size() + " split CSVs to " + outDir.getName());
            } else {
                statusLabel.setText("Exported " + particlesCsv.getName() + " & " + summaryCsv.getName());
            }
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(this, "Export failed: " + ex.getMessage(), "Error", JOptionPane.ERROR_MESSAGE);
        }
    }

    // ===== ImageListener =====

    @Override
    public void imageOpened(final ImagePlus imp) {
        SwingUtilities.invokeLater(new Runnable() {
            @Override
            public void run() {
                switchActiveImage(imp);
            }
        });
    }

    @Override
    public void imageClosed(final ImagePlus imp) {
        SwingUtilities.invokeLater(new Runnable() {
            @Override
            public void run() {
                documents.remove(imp);
                if (imp == activeImage) {
                    activeImage = WindowManager.getCurrentImage();
                    if (activeImage != null) {
                        switchActiveImage(activeImage);
                    } else {
                        imageTitleLabel.setText("No image open");
                        roiTableModel.setRowCount(0);
                        statsTableModel.setRowCount(0);
                    }
                }
            }
        });
    }

    @Override
    public void imageUpdated(ImagePlus imp) {
        // No-op to avoid excessive re-renders on pixel/LUT updates.
    }

    // ===== AdvancedRoiBridge.BridgeHandler =====

    @Override
    public boolean isActiveFor(ImagePlus imp) {
        return isVisible() && imp != null;
    }

    @Override
    public List<String> addRois(ImagePlus imp, List<Roi> rois, String source) {
        AnnotationDocument doc = getDocumentFor(imp, true);
        String activeCatUuid = doc.getActiveCategoryUuid() != null
                ? doc.getActiveCategoryUuid()
                : registry.getDefaultCategory().getId();
        CategoryDefinition cat = registry.getById(activeCatUuid);
        List<ManagedRoi> toAdd = new ArrayList<ManagedRoi>(rois.size());
        List<String> uids = new ArrayList<String>(rois.size());
        for (Roi roi : rois) {
            if (roi == null) {
                continue;
            }
            Roi clone = (Roi) roi.clone();
            ManagedRoi mr = ManagedRoi.fromRoi(clone, activeCatUuid, source);
            if (clone.getName() == null || clone.getName().trim().isEmpty()) {
                mr.setName(doc.nextAutoName(source != null ? source : "roi"));
            }
            mr.syncMetadataToRoi(cat != null ? cat : registry.getById(mr.getCategoryUuid()));
            toAdd.add(mr);
            uids.add(mr.getUid());
        }
        doc.addRois(toAdd);
        statusLabel.setText("Received " + toAdd.size() + " ROIs from " + (source == null ? "external" : source) + ".");
        return uids;
    }

    @Override
    public int removeRoisByUid(ImagePlus imp, List<String> uids) {
        AnnotationDocument doc = getDocumentFor(imp, false);
        if (doc == null) {
            return 0;
        }
        return doc.removeByUids(uids).size();
    }

    @Override
    public List<Roi> getRois(ImagePlus imp) {
        AnnotationDocument doc = getDocumentFor(imp, false);
        if (doc == null) {
            return Collections.emptyList();
        }
        List<Roi> list = new ArrayList<Roi>();
        for (ManagedRoi mr : doc.getRois()) {
            if (mr.getRoi() != null) {
                list.add((Roi) mr.getRoi().clone());
            }
        }
        return list;
    }

    @Override
    public String getActiveCategoryUuid(ImagePlus imp) {
        AnnotationDocument doc = getDocumentFor(imp, false);
        if (doc != null && doc.getActiveCategoryUuid() != null) {
            return doc.getActiveCategoryUuid();
        }
        return registry.getDefaultCategory().getId();
    }
}
