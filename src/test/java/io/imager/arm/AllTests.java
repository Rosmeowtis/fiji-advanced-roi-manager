package io.imager.arm;

import ij.ImagePlus;
import ij.ImageStack;
import ij.gui.Line;
import ij.gui.PolygonRoi;
import ij.gui.Roi;
import ij.io.RoiEncoder;
import ij.measure.Calibration;
import ij.measure.Measurements;
import ij.measure.ResultsTable;
import ij.plugin.filter.Analyzer;
import ij.process.ByteProcessor;
import ij.process.ImageProcessor;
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
import io.imager.arm.render.RoiHitTester;

import java.awt.geom.Rectangle2D;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Self-contained unit test suite (runs without external JUnit jars on both JDK 8 and JDK 17).
 */
public class AllTests {
    private static int passed = 0;

    public static void main(String[] args) throws Exception {
        testTaxonomyAndI18n();
        testRoiHitTester();
        testMeasurementsSummaryAndCsv();
        testSidecarRoundTripAndLegacyZip();
        testUndoRedoAndBridgeMixedRois();
        testDistinctPaletteAndRecolor();
        testImageJMeasurementsCompatibility();
        System.out.println("ALL TESTS PASSED (" + passed + " assertions)");
    }

    private static void testTaxonomyAndI18n() throws Exception {
        File tmpDir = Files.createTempDirectory("arm-tax-test").toFile();
        File cfg = new File(tmpDir, "taxonomy.json");
        TaxonomyRegistry reg = new TaxonomyRegistry(cfg);
        reg.load();
        assertTrue(reg.getAll().size() >= 5, "Default preset should have >= 5 categories");

        CategoryDefinition porous = CategoryDefinition.createNew(
                "porous_sponge_sphere", "多孔海绵球状", "Porous Sponge Sphere", "#16A34A", 5, 50, 0);
        CategoryDefinition added = reg.addCategory(porous);
        assertEquals("多孔海绵球状", added.resolveDisplayName("zh-CN"), "zh-CN display name");
        assertEquals("多孔海绵球状", added.resolveDisplayName("zh"), "zh prefix fallback");
        assertEquals("Porous Sponge Sphere", added.resolveDisplayName("en-US"), "en-US prefix fallback");
        assertEquals("Porous Sponge Sphere", added.resolveDisplayName("fr-FR"), "unknown locale -> en fallback");
        UUID.fromString(added.getId()); // valid UUIDv4
        reg.save();

        // Reload into fresh registry
        TaxonomyRegistry reg2 = new TaxonomyRegistry(cfg);
        reg2.load();
        CategoryDefinition reloaded = reg2.getById(added.getId());
        assertTrue(reloaded != null, "Reloaded category must exist by UUID");
        assertEquals("多孔海绵球状", reloaded.resolveDisplayName("zh-CN"), "Reloaded zh-CN");

        // Colleague snapshot merge
        CategoryDefinition colleagueOnly = CategoryDefinition.createNew(
                "hollow_shell", "空心壳状", "Hollow Shell", "#DC2626", 5, 60, 0);
        List<CategoryDefinition> merged = reg2.mergeMissingFromSnapshot(Collections.singletonList(colleagueOnly));
        assertEquals(1, merged.size(), "One new colleague category merged");
        assertTrue(reg2.getById(colleagueOnly.getId()) != null, "Merged category lookup by UUID");
        assertEquals(-1, reg2.getById(colleagueOnly.getId()).getShortcutDigit(), "Conflicting shortcut cleared");
        deleteTree(tmpDir);
    }

    private static void testRoiHitTester() {
        TaxonomyRegistry reg = new TaxonomyRegistry(null);
        reg.initDefaults();
        CategoryDefinition c1 = reg.getByKey("single_crystal");
        CategoryDefinition c2 = reg.getByKey("dendritic");
        AnnotationDocument doc = new AnnotationDocument(c1.getId());

        // Large outer polygon (10,10)-(110,110)
        PolygonRoi outer = new PolygonRoi(new int[]{10, 110, 110, 10}, new int[]{10, 10, 110, 110}, 4, Roi.POLYGON);
        ManagedRoi mrOuter = ManagedRoi.fromRoi(outer, c2.getId(), "samj");
        mrOuter.setName("outer");

        // Nested small particle (40,40)-(60,60)
        PolygonRoi inner = new PolygonRoi(new int[]{40, 60, 60, 40}, new int[]{40, 40, 60, 60}, 4, Roi.POLYGON);
        ManagedRoi mrInner = ManagedRoi.fromRoi(inner, c1.getId(), "samj");
        mrInner.setName("inner");

        // Horizontal line y=150 from x=20 to x=80 (zero height bbox)
        Line hLine = new Line(20, 150, 80, 150);
        ManagedRoi mrLine = ManagedRoi.fromRoi(hLine, c1.getId(), "line");
        mrLine.setName("hline");

        // Concave L-shaped polygon whose bbox top-right (260,20)-(290,50) is empty
        PolygonRoi lShape = new PolygonRoi(
                new int[]{200, 230, 230, 300, 300, 200},
                new int[]{10, 10, 70, 70, 100, 100},
                6, Roi.POLYGON);
        ManagedRoi mrL = ManagedRoi.fromRoi(lShape, c2.getId(), "manual");
        mrL.setName("lshape");

        doc.addRois(Arrays.asList(mrOuter, mrInner, mrLine, mrL));

        // Nested point hit selects smallest particle
        ManagedRoi hitNested = RoiHitTester.hitTestPoint(doc, reg, 50, 50, 5.0);
        assertTrue(hitNested != null && "inner".equals(hitNested.getName()), "Nested small particle wins hit test");

        // Line proximity hit
        ManagedRoi hitLine = RoiHitTester.hitTestPoint(doc, reg, 50, 153, 5.0);
        assertTrue(hitLine != null && "hline".equals(hitLine.getName()), "Line hit within tolerance");

        // CONTAIN box around inner only (should NOT select outer)
        List<String> contained = RoiHitTester.hitTestBox(doc, reg, new Rectangle2D.Double(35, 35, 30, 30), true);
        assertEquals(1, contained.size(), "Contain box selects only inner");
        assertEquals(mrInner.getUid(), contained.get(0), "Contained UID matches inner");

        // INTERSECT box across horizontal line (height crosses y=150)
        List<String> lineIntersect = RoiHitTester.hitTestBox(doc, reg, new Rectangle2D.Double(40, 140, 10, 20), false);
        assertEquals(1, lineIntersect.size(), "Intersect box hits zero-height line");
        assertEquals(mrLine.getUid(), lineIntersect.get(0), "Intersect UID matches hline");

        // CONTAIN box around horizontal line
        List<String> lineContain = RoiHitTester.hitTestBox(doc, reg, new Rectangle2D.Double(15, 145, 70, 10), true);
        assertEquals(1, lineContain.size(), "Contain box selects zero-height line");

        // INTERSECT box in empty notch of concave L-shape must NOT hit lshape
        List<String> notchHit = RoiHitTester.hitTestBox(doc, reg, new Rectangle2D.Double(250, 20, 40, 40), false);
        assertEquals(0, notchHit.size(), "Concave L-shape notch should not false-positive intersect");

        // Hidden category exclusion
        reg.setVisible(c1.getId(), false);
        ManagedRoi hiddenHit = RoiHitTester.hitTestPoint(doc, reg, 50, 50, 5.0);
        assertTrue(hiddenHit != null && "outer".equals(hiddenHit.getName()), "Hidden inner skipped -> outer hit");

        // Solo category filtering
        reg.setVisible(c1.getId(), true);
        doc.setSoloCategoryUuid(c1.getId());
        List<String> soloHits = RoiHitTester.hitTestBox(doc, reg, new Rectangle2D.Double(0, 0, 350, 200), false);
        assertEquals(2, soloHits.size(), "Solo c1 returns inner + hline only");
    }

    private static void testMeasurementsSummaryAndCsv() throws Exception {
        File tmpDir = Files.createTempDirectory("arm-meas-test").toFile();
        TaxonomyRegistry reg = new TaxonomyRegistry(new File(tmpDir, "taxonomy.json"));
        reg.initDefaults();
        CategoryDefinition single = reg.getByKey("single_crystal");
        CategoryDefinition flower = reg.getByKey("flower_ball");

        ImagePlus imp = new ImagePlus("sem_test.tif", new ByteProcessor(200, 200));
        Calibration cal = new Calibration();
        cal.pixelWidth = 0.5;
        cal.pixelHeight = 0.5;
        cal.setUnit("um");
        imp.setCalibration(cal);

        AnnotationDocument doc = new AnnotationDocument(single.getId());
        // 20x10 rectangle polygon -> MaxFeret = hypot(10,5) um = 11.1803 um, MinFeret = 5 um, Area = 50 um^2
        PolygonRoi rectPoly = new PolygonRoi(new int[]{10, 30, 30, 10}, new int[]{10, 10, 20, 20}, 4, Roi.POLYGON);
        ManagedRoi mrPoly = ManagedRoi.fromRoi(rectPoly, single.getId(), "samj");
        mrPoly.setName("p1");

        // Horizontal line length 40 px = 20.0 um
        Line line = new Line(10, 60, 50, 60);
        ManagedRoi mrLine = ManagedRoi.fromRoi(line, flower.getId(), "line");
        mrLine.setName("l1");

        doc.addRois(Arrays.asList(mrPoly, mrLine));

        List<ParticleMeasurement> rows = MeasurementService.measureAll(imp, doc, reg, DiameterMetric.MAX_FERET, "zh-CN");
        assertEquals(2, rows.size(), "Measured 2 ROIs");

        ParticleMeasurement mp = rows.get(0);
        double expectedMaxFeret = Math.hypot(10.0, 5.0);
        assertNear(expectedMaxFeret, mp.maxFeret, 0.2, "Polygon MaxFeret");
        assertNear(expectedMaxFeret, mp.diameter, 0.2, "Default contour diameter == MaxFeret");
        assertNear(5.0, mp.minFeret, 0.2, "Polygon MinFeret");
        assertNear(50.0, mp.area, 2.0, "Polygon Area");
        assertNear(2.0 * Math.sqrt(mp.area / Math.PI), mp.ecd, 0.01, "Polygon ECD");
        assertNear(1.0, mp.solidity, 0.02, "Rectangle solidity ~1.0");
        assertEquals("\u00b5m", mp.unit, "Calibration unit");

        ParticleMeasurement ml = rows.get(1);
        assertEquals("Line", ml.roiType, "Line roiType");
        assertNear(20.0, ml.length, 0.01, "Line calibrated length");
        assertNear(20.0, ml.diameter, 0.01, "Line diameter == length");
        assertTrue(Double.isNaN(ml.maxFeret), "Line maxFeret is NaN");

        // Verify ECD metric switch
        List<ParticleMeasurement> ecdRows = MeasurementService.measureAll(imp, doc, reg, DiameterMetric.ECD, "en");
        assertNear(ecdRows.get(0).ecd, ecdRows.get(0).diameter, 0.001, "ECD metric switch");

        List<CategorySummaryStats> stats = CategorySummaryStats.summarize(rows, reg, "zh-CN");
        assertEquals(3, stats.size(), "2 active categories + ALL row");
        CategorySummaryStats all = stats.get(stats.size() - 1);
        assertEquals(CategorySummaryStats.ALL_UUID, all.categoryUuid, "Last row is ALL");
        assertEquals(2, all.count, "ALL count == 2");
        assertNear(100.0, all.countPercent, 0.01, "ALL percent == 100");
        assertNear((mp.diameter + ml.diameter) * 0.5, all.mean, 0.01, "ALL mean");

        // Percentile check
        double[] sample = new double[]{10, 20, 30, 40, 50};
        assertNear(30.0, CategorySummaryStats.percentile(sample, 0.50), 0.001, "D50 median");
        assertNear(14.0, CategorySummaryStats.percentile(sample, 0.10), 0.001, "D10 linear interp");
        assertNear(46.0, CategorySummaryStats.percentile(sample, 0.90), 0.001, "D90 linear interp");

        // CSV export UTF-8 BOM check
        File pCsv = new File(tmpDir, "particles.csv");
        File sCsv = new File(tmpDir, "summary.csv");
        CsvExporter.exportParticlesCsv(pCsv, rows);
        CsvExporter.exportSummaryCsv(sCsv, imp.getTitle(), stats);
        List<File> splits = CsvExporter.exportSplitByCategory(tmpDir, "sem_test", rows);
        assertEquals(2, splits.size(), "2 split CSVs");

        byte[] raw = Files.readAllBytes(pCsv.toPath());
        assertTrue(raw.length > 3 && (raw[0] & 0xFF) == 0xEF && (raw[1] & 0xFF) == 0xBB && (raw[2] & 0xFF) == 0xBF,
                "Particles CSV starts with UTF-8 BOM");
        String csvText = new String(raw, 3, raw.length - 3, StandardCharsets.UTF_8);
        assertTrue(csvText.contains("晶面单晶体"), "Particles CSV preserves zh-CN category name");
        assertTrue(csvText.contains(single.getId()), "Particles CSV contains immutable category UUID");

        deleteTree(tmpDir);
    }

    private static void testSidecarRoundTripAndLegacyZip() throws Exception {
        File tmpDir = Files.createTempDirectory("arm-io-test").toFile();
        TaxonomyRegistry regSave = new TaxonomyRegistry(new File(tmpDir, "tax_save.json"));
        regSave.initDefaults();
        CategoryDefinition custom = CategoryDefinition.createNew(
                "porous_sponge", "多孔海绵球状", "Porous Sponge", "#15803D", 5, 55, 0);
        custom = regSave.addCategory(custom);

        ImagePlus imp = new ImagePlus("sample_sem.tif", new ByteProcessor(128, 128));
        AnnotationDocument doc = new AnnotationDocument(custom.getId());
        PolygonRoi poly = new PolygonRoi(new int[]{5, 25, 25, 5}, new int[]{5, 5, 25, 25}, 4, Roi.POLYGON);
        ManagedRoi mr1 = ManagedRoi.fromRoi(poly, custom.getId(), "samj");
        mr1.setName("sponge_1");
        mr1.syncMetadataToRoi(custom);

        Line line = new Line(30, 30, 60, 40);
        ManagedRoi mr2 = ManagedRoi.fromRoi(line, regSave.getByKey("single_crystal").getId(), "line");
        mr2.setName("diag_1");
        mr2.syncMetadataToRoi(regSave.getByKey("single_crystal"));
        doc.addRois(Arrays.asList(mr1, mr2));

        File zipFile = new File(tmpDir, "sample_sem.rois.zip");
        File jsonFile = new File(tmpDir, "sample_sem.semroi.json");
        SidecarStorage.save(imp, doc, regSave, zipFile, jsonFile);
        assertTrue(zipFile.isFile() && zipFile.length() > 0, "ZIP created");
        assertTrue(jsonFile.isFile() && jsonFile.length() > 0, "JSON created");

        // Verify fresh registry WITHOUT custom category automatically discovers & merges it!
        TaxonomyRegistry regLoad = new TaxonomyRegistry(new File(tmpDir, "tax_load.json"));
        regLoad.initDefaults();
        SidecarStorage.LoadResult lr = SidecarStorage.load(zipFile, jsonFile, regLoad);
        assertEquals(2, lr.rois.size(), "Loaded 2 ROIs");
        assertTrue(regLoad.getById(custom.getId()) != null, "Missing colleague category auto-merged from JSON");
        assertEquals("多孔海绵球状", regLoad.getById(custom.getId()).resolveDisplayName("zh-CN"), "Merged i18n name");
        assertEquals(custom.getId(), lr.rois.get(0).getCategoryUuid(), "ROI 1 UUID preserved");
        assertEquals("samj", lr.rois.get(0).getSource(), "ROI 1 source preserved");
        assertEquals("Line", lr.rois.get(1).getRoiTypeLabel(), "ROI 2 Line geometry preserved");
        assertEquals(mr1.getUid(), lr.rois.get(0).getUid(), "ROI 1 UID preserved");

        // Verify ROI color was NOT clobbered by ImageJ setGroup()
        assertEquals(custom.getStrokeColor(), lr.rois.get(0).getRoi().getStrokeColor(),
                "Stroke color preserved over ImageJ default group color");

        // Legacy standalone .rois.zip without JSON
        File legacyZip = new File(tmpDir, "legacy.rois.zip");
        Roi rawRoi = new PolygonRoi(new int[]{2, 12, 12, 2}, new int[]{2, 2, 12, 12}, 4, Roi.POLYGON);
        rawRoi.setName("legacy_poly");
        byte[] roiBytes = RoiEncoder.saveAsByteArray(rawRoi);
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(legacyZip))) {
            zos.putNextEntry(new ZipEntry("legacy_poly.roi"));
            zos.write(roiBytes);
            zos.closeEntry();
        }
        SidecarStorage.LoadResult legacyRes = SidecarStorage.load(legacyZip, new File(tmpDir, "missing.semroi.json"), regLoad);
        assertEquals(1, legacyRes.rois.size(), "Legacy ZIP loaded");
        assertEquals(regLoad.getDefaultCategory().getId(), legacyRes.rois.get(0).getCategoryUuid(),
                "Legacy ROI falls back to default category");

        deleteTree(tmpDir);
    }

    private static void testUndoRedoAndBridgeMixedRois() {
        final TaxonomyRegistry reg = new TaxonomyRegistry(null);
        reg.initDefaults();
        final CategoryDefinition c1 = reg.getByKey("single_crystal");
        final CategoryDefinition c2 = reg.getByKey("dendritic");
        final AnnotationDocument doc = new AnnotationDocument(c1.getId());
        final ImagePlus imp = new ImagePlus("bridge.tif", new ByteProcessor(100, 100));

        // Register headless bridge handler
        AdvancedRoiBridge.setHandler(new AdvancedRoiBridge.BridgeHandler() {
            @Override
            public boolean isActiveFor(ImagePlus target) {
                return target == imp;
            }

            @Override
            public List<String> addRois(ImagePlus target, List<Roi> rois, String source) {
                List<ManagedRoi> toAdd = new ArrayList<ManagedRoi>();
                List<String> uids = new ArrayList<String>();
                for (Roi r : rois) {
                    ManagedRoi mr = ManagedRoi.fromRoi((Roi) r.clone(), doc.getActiveCategoryUuid(), source);
                    mr.syncMetadataToRoi(reg.getById(mr.getCategoryUuid()));
                    toAdd.add(mr);
                    uids.add(mr.getUid());
                }
                doc.addRois(toAdd);
                return uids;
            }

            @Override
            public int removeRoisByUid(ImagePlus target, List<String> uids) {
                return doc.removeByUids(uids).size();
            }

            @Override
            public List<Roi> getRois(ImagePlus target) {
                List<Roi> out = new ArrayList<Roi>();
                for (ManagedRoi mr : doc.getRois()) {
                    out.add(mr.getRoi());
                }
                return out;
            }

            @Override
            public String getActiveCategoryUuid(ImagePlus target) {
                return doc.getActiveCategoryUuid();
            }
        });

        try {
            assertTrue(AdvancedRoiBridge.isAvailable(), "Bridge available");
            assertTrue(AdvancedRoiBridge.isActiveFor(imp), "Bridge active for imp");

            PolygonRoi p = new PolygonRoi(new int[]{5, 15, 15, 5}, new int[]{5, 5, 15, 15}, 4, Roi.POLYGON);
            Line l = new Line(20, 20, 40, 40);
            List<String> uids = AdvancedRoiBridge.addRois(imp, Arrays.<Roi>asList(p, l), "samj");
            assertEquals(2, uids.size(), "Bridge added mixed Polygon + Line");
            assertEquals(2, doc.size(), "Doc holds 2 mixed ROIs");

            doc.reclassify(Collections.singletonList(uids.get(0)), c2.getId());
            assertEquals(c2.getId(), doc.getByUid(uids.get(0)).getCategoryUuid(), "Reclassified");
            assertTrue(doc.undo(), "Undo reclassify");
            assertEquals(c1.getId(), doc.getByUid(uids.get(0)).getCategoryUuid(), "Undo restored original category");
            assertTrue(doc.redo(), "Redo reclassify");
            assertEquals(c2.getId(), doc.getByUid(uids.get(0)).getCategoryUuid(), "Redo applied category");

            int removed = AdvancedRoiBridge.removeRoisByUid(imp, Collections.singletonList(uids.get(1)));
            assertEquals(1, removed, "Removed Line ROI via bridge UID without ClassCastException");
            assertEquals(1, doc.size(), "1 ROI remaining");
            assertTrue(doc.undo(), "Undo delete restored Line ROI");
            assertEquals(2, doc.size(), "2 ROIs restored");
        } finally {
            AdvancedRoiBridge.setHandler(null);
        }
    }

    private static void testDistinctPaletteAndRecolor() throws Exception {
        assertNear(0.0, DistinctColorPalette.deltaE2000(0x123456, 0x123456), 1e-9, "DeltaE00 identical colors");
        double d1 = DistinctColorPalette.deltaE2000(0x2563EB, 0xEA580C);
        double d2 = DistinctColorPalette.deltaE2000(0xEA580C, 0x2563EB);
        assertNear(51.91766, d1, 0.001, "CIEDE2000 blue/orange reference");
        assertNear(d1, d2, 1e-9, "CIEDE2000 symmetric");

        DistinctColorPalette.Palette p5 = DistinctColorPalette.forCategoryCount(5);
        assertEquals(5, p5.getColors().size(), "Palette size 5");
        assertEquals(5, new HashSet<String>(p5.getColors()).size(), "5 palette colors unique");
        for (String hex : p5.getColors()) {
            assertTrue(hex.matches("#[0-9A-F]{6}"), "Palette hex format: " + hex);
        }
        double actualMin5 = minPairwiseDeltaE(p5.getColors());
        assertNear(actualMin5, p5.getMinDeltaE00(), 1e-6, "Reported min DeltaE00 matches colors");
        assertTrue(actualMin5 >= 45.0, "5 categories pair at least 45 DeltaE00 apart (got " + actualMin5 + ")");
        assertEquals(p5.getColors(), DistinctColorPalette.forCategoryCount(5).getColors(), "Palette deterministic");

        DistinctColorPalette.Palette p10 = DistinctColorPalette.forCategoryCount(10);
        assertEquals(10, new HashSet<String>(p10.getColors()).size(), "10 palette colors unique");
        assertTrue(p10.getMinDeltaE00() >= 30.0, "10 categories pair at least 30 DeltaE00 apart");
        DistinctColorPalette.Palette p20 = DistinctColorPalette.forCategoryCount(20);
        assertEquals(20, new HashSet<String>(p20.getColors()).size(), "20 palette colors unique");
        assertTrue(p20.getMinDeltaE00() >= 18.0, "20 categories remain perceptually spread");

        File tmpDir = Files.createTempDirectory("arm-color-test").toFile();
        File cfg = new File(tmpDir, "taxonomy.json");
        TaxonomyRegistry reg = new TaxonomyRegistry(cfg);
        reg.load();
        CategoryDefinition porous = reg.addCategory(CategoryDefinition.createNew(
                "porous_sponge_sphere", "多孔海绵球状", "Porous Sponge Sphere", "#16A34A", 5, 50, 0));
        int n = reg.getAll().size();
        assertEquals(6, n, "5 presets + custom morphology");
        CategoryDefinition single = reg.getByKey("single_crystal");

        ImagePlus imp = new ImagePlus("recolor_test", new ByteProcessor(64, 64));
        AnnotationDocument doc = new AnnotationDocument(single.getId());
        PolygonRoi poly = new PolygonRoi(new int[]{5, 25, 25, 5}, new int[]{5, 5, 25, 25}, 4, Roi.POLYGON);
        ManagedRoi mr = ManagedRoi.fromRoi(poly, single.getId(), "samj");
        mr.setName("c1");
        doc.addRoi(mr);
        final int[] changes = new int[]{0};
        Runnable listener = new Runnable() {
            @Override
            public void run() {
                changes[0]++;
            }
        };
        reg.addChangeListener(listener);

        DistinctColorPalette.Palette applied = reg.recolorAllCategories();
        assertEquals(n, applied.size(), "Recolor assigns one color per category");
        assertEquals(1, changes[0], "Recolor fires one taxonomy change notification");
        Set<String> assigned = new HashSet<String>();
        List<CategoryDefinition> after = reg.getAll();
        for (int i = 0; i < after.size(); i++) {
            String hex = after.get(i).getStrokeHex();
            assertEquals(applied.getColors().get(i), hex, "Category color follows palette order");
            assigned.add(hex);
            assertEquals(applied.getColors().get(i), CategoryDefinition.toHex(after.get(i).getStrokeColor()), "Stroke color parses hex");
        }
        assertEquals(n, assigned.size(), "All recolored categories have distinct colors");
        double actualMin6 = minPairwiseDeltaE(applied.getColors());
        assertNear(actualMin6, applied.getMinDeltaE00(), 1e-6, "Recolor reports actual min DeltaE00");
        assertTrue(actualMin6 >= 30.0, "6 categories pair at least 30 DeltaE00 apart (got " + actualMin6 + ")");
        assertEquals(single.getId(), after.get(0).getId(), "Recolor preserves immutable category UUID");
        assertEquals("晶面单晶体", reg.getById(single.getId()).resolveDisplayName("zh-CN"), "Recolor preserves i18n name");
        assertTrue(reg.getById(porous.getId()) != null, "Custom morphology survives recolor");

        OverlayRenderer.render(imp, doc, reg);
        assertEquals(after.get(0).getStrokeColor(), imp.getOverlay().get(0).getStrokeColor(), "Existing ROI overlay uses recolored stroke color");
        java.awt.Color expectedFill = after.get(0).getFillColor(Math.round(255.0f * (doc.getFillOpacityPercent() / 100.0f)));
        assertEquals(expectedFill, imp.getOverlay().get(0).getFillColor(), "Existing ROI overlay keeps recolored translucent fill");

        reg.removeChangeListener(listener);
        reg.save();
        TaxonomyRegistry reloaded = new TaxonomyRegistry(cfg);
        reloaded.load();
        for (int i = 0; i < after.size(); i++) {
            CategoryDefinition rc = reloaded.getById(after.get(i).getId());
            assertTrue(rc != null, "Recolored category persists by UUID");
            assertEquals(after.get(i).getStrokeHex(), rc.getStrokeHex(), "Recolored hex persists to taxonomy.json");
        }
        deleteTree(tmpDir);
    }

    private static void testImageJMeasurementsCompatibility() throws Exception {
        File tmpDir = Files.createTempDirectory("arm-ij-meas-test").toFile();
        TaxonomyRegistry reg = new TaxonomyRegistry(new File(tmpDir, "taxonomy.json"));
        reg.initDefaults();
        CategoryDefinition single = reg.getByKey("single_crystal");
        CategoryDefinition flower = reg.getByKey("flower_ball");

        ByteProcessor bp = new ByteProcessor(120, 120);
        for (int y = 0; y < 120; y++) {
            for (int x = 0; x < 120; x++) {
                bp.set(x, y, (x + 2 * y) % 256);
            }
        }
        ImagePlus imp = new ImagePlus("sem_ij_native.tif", bp);
        Calibration cal = new Calibration();
        cal.pixelWidth = 0.5;
        cal.pixelHeight = 0.5;
        cal.setUnit("um");
        imp.setCalibration(cal);
        Roi activeRoi = new Roi(2, 2, 10, 10);
        imp.setRoi(activeRoi);

        AnnotationDocument doc = new AnnotationDocument(single.getId());
        PolygonRoi rectPoly = new PolygonRoi(new int[]{10, 30, 30, 10}, new int[]{10, 10, 20, 20}, 4, Roi.POLYGON);
        ManagedRoi mrPoly = ManagedRoi.fromRoi(rectPoly, single.getId(), "samj");
        mrPoly.setName("p1");
        Line line = new Line(10, 60, 50, 60);
        ManagedRoi mrLine = ManagedRoi.fromRoi(line, flower.getId(), "line");
        mrLine.setName("l1");
        doc.addRois(Arrays.asList(mrPoly, mrLine));
        List<ParticleMeasurement> base = MeasurementService.measureAll(imp, doc, reg, DiameterMetric.MAX_FERET, "en");
        assertTrue(base.get(0).imagejMeasurements.isEmpty(), "Live ARM measurement stays independent of native analyzer");

        int savedFlags = Analyzer.getMeasurements();
        int savedSystemRows = Analyzer.getResultsTable().size();
        try {
            // Default ImageJ options: Area + Mean gray value + Min & max gray value
            Analyzer.setMeasurements(Measurements.AREA | Measurements.MEAN | Measurements.MIN_MAX);
            List<ParticleMeasurement> enriched = ImageJMeasurementService.enrichForExport(imp, doc, base);
            assertEquals(2, enriched.size(), "Enriched rows keep count");
            ParticleMeasurement polyRow = enriched.get(0);
            Map<String, Double> nativePoly = polyRow.imagejMeasurements;
            assertEquals(4, nativePoly.size(), "Default flags add exactly 4 numeric native columns for polygon");
            assertNear(50.0, nativePoly.get("IJ_Area"), 0.001, "Native calibrated Area");
            assertNear(48.5, nativePoly.get("IJ_Mean"), 0.001, "Native Mean gray value");
            assertNear(30.0, nativePoly.get("IJ_Min"), 0.001, "Native Min gray value");
            assertNear(67.0, nativePoly.get("IJ_Max"), 0.001, "Native Max gray value");
            assertTrue(!nativePoly.containsKey("IJ_StdDev"), "Unchecked StdDev absent");
            assertTrue(!nativePoly.containsKey("IJ_Feret"), "Unchecked Feret absent");
            assertTrue(polyRow.imagejLabel == null, "Display label null when unchecked");
            assertNear(base.get(0).maxFeret, polyRow.maxFeret, 0.0, "ARM MaxFeret unchanged by native enrichment");
            assertEquals(base.get(0).roiUid, polyRow.roiUid, "ARM ROI UUID preserved");
            assertEquals(base.get(0).categoryName, polyRow.categoryName, "ARM category preserved");

            ParticleMeasurement lineRow = enriched.get(1);
            assertNear(150.0, lineRow.imagejMeasurements.get("IJ_Mean"), 0.001, "Native line profile Mean");
            assertNear(20.0, lineRow.imagejMeasurements.get("IJ_Length"), 0.001, "Native calibrated line Length");
            assertEquals("Line", lineRow.roiType, "ARM line metadata preserved");
            assertTrue(imp.getRoi() == activeRoi, "Enrichment leaves active ROI untouched");
            assertNear(ImageProcessor.NO_THRESHOLD, bp.getMinThreshold(), 0.0, "Enrichment leaves processor threshold untouched");
            assertEquals(savedSystemRows, Analyzer.getResultsTable().size(), "System ResultsTable has no rows added");

            File pCsv = new File(tmpDir, "native_particles.csv");
            CsvExporter.exportParticlesCsv(pCsv, enriched);
            String csvText = new String(Files.readAllBytes(pCsv.toPath()), StandardCharsets.UTF_8);
            String[] csvLines = csvText.split("\r\n");
            String[] csvHeader = csvLines[0].split(",", -1);
            int meanCol = Arrays.asList(csvHeader).indexOf("IJ_Mean");
            int angleCol = Arrays.asList(csvHeader).indexOf("IJ_Angle");
            int lengthCol = Arrays.asList(csvHeader).indexOf("IJ_Length");
            assertTrue(meanCol >= 0 && angleCol >= 0 && lengthCol >= 0, "Particle CSV header appends selected IJ_ columns");
            String[] polyCsvRow = csvLines[1].split(",", -1);
            assertNear(48.5, Double.parseDouble(polyCsvRow[meanCol]), 0.001, "CSV IJ_Mean numeric value");
            assertEquals("", polyCsvRow[angleCol], "CSV leaves inapplicable native line column empty");
            assertEquals(csvHeader.length, polyCsvRow.length, "CSV row width matches dynamic header");

            List<File> splitFiles = CsvExporter.exportSplitByCategory(tmpDir, "native", enriched);
            assertEquals(2, splitFiles.size(), "Native columns exported to both split CSVs");
            String splitText = new String(Files.readAllBytes(splitFiles.get(0).toPath()), StandardCharsets.UTF_8);
            assertTrue(splitText.contains("IJ_Mean") && splitText.contains("IJ_Area"), "Split CSV includes native columns");
            assertTrue(splitText.contains("IJ_Angle") && splitText.contains("IJ_Length"), "Split CSVs share the full native column schema even when a category has only polygons");

            ResultsTable rt = CsvExporter.populateResultsTable(enriched, null);
            assertTrue(Arrays.asList(rt.getHeadings()).contains("IJ_Mean"), "ResultsTable includes IJ_Mean column");
            assertNear(48.5, rt.getValue("IJ_Mean", 0), 0.001, "ResultsTable polygon native Mean");
            assertNear(150.0, rt.getValue("IJ_Mean", 1), 0.001, "ResultsTable line native Mean");
            assertNear(20.0, rt.getValue("IJ_Length", 1), 0.001, "ResultsTable line native Length");

            // All common numeric measurement options
            int richFlags = Measurements.AREA | Measurements.MEAN | Measurements.STD_DEV | Measurements.MODE
                    | Measurements.MIN_MAX | Measurements.CENTROID | Measurements.CENTER_OF_MASS
                    | Measurements.PERIMETER | Measurements.RECT | Measurements.ELLIPSE
                    | Measurements.SHAPE_DESCRIPTORS | Measurements.FERET | Measurements.INTEGRATED_DENSITY
                    | Measurements.MEDIAN | Measurements.SKEWNESS | Measurements.KURTOSIS | Measurements.AREA_FRACTION;
            Analyzer.setMeasurements(richFlags);
            List<ParticleMeasurement> richRows = ImageJMeasurementService.enrichForExport(imp, doc, base);
            Map<String, Double> rich = richRows.get(0).imagejMeasurements;
            String[] expectedKeys = new String[]{"IJ_Area", "IJ_Mean", "IJ_StdDev", "IJ_Mode", "IJ_Min", "IJ_Max",
                    "IJ_X", "IJ_Y", "IJ_XM", "IJ_YM", "IJ_Perim.", "IJ_BX", "IJ_BY", "IJ_Width", "IJ_Height",
                    "IJ_Major", "IJ_Minor", "IJ_Angle", "IJ_Circ.", "IJ_AR", "IJ_Round", "IJ_Solidity",
                    "IJ_Feret", "IJ_FeretX", "IJ_FeretY", "IJ_FeretAngle", "IJ_MinFeret", "IJ_IntDen",
                    "IJ_RawIntDen", "IJ_Median", "IJ_Skew", "IJ_Kurt", "IJ_%Area"};
            for (String key : expectedKeys) {
                assertTrue(rich.containsKey(key), "Selected native metric exported: " + key);
            }
            assertTrue(!rich.containsKey("IJ_Group") && !rich.containsKey("IJ_GroupName"), "ARM internal ROI group metadata not leaked as native columns");
            assertNear(2425.0, rich.get("IJ_IntDen"), 0.001, "Native IntDen = calibrated area * mean");
            assertNear(9700.0, rich.get("IJ_RawIntDen"), 0.001, "Native RawIntDen = pixel count * mean");
            assertNear(8.1598354501, rich.get("IJ_StdDev"), 0.0001, "Native gray-value standard deviation");
            assertNear(49.0, rich.get("IJ_Median"), 0.001, "Native median gray value");
            assertNear(base.get(0).area, richRows.get(0).area, 0.0, "ARM Area unchanged with rich native options");
            assertNear(base.get(0).circularity, richRows.get(0).circularity, 0.0, "ARM Circularity unchanged with rich native options");

            // Changing Set Measurements changes the exported columns
            Analyzer.setMeasurements(Measurements.MEAN);
            List<ParticleMeasurement> onlyMean = ImageJMeasurementService.enrichForExport(imp, doc, base);
            assertEquals(Collections.singleton("IJ_Mean"), onlyMean.get(0).imagejMeasurements.keySet(), "Only MEAN selected -> only IJ_Mean for area ROI");
            Analyzer.setMeasurements(Measurements.AREA);
            List<ParticleMeasurement> onlyArea = ImageJMeasurementService.enrichForExport(imp, doc, base);
            assertEquals(Collections.singleton("IJ_Area"), onlyArea.get(0).imagejMeasurements.keySet(), "Only AREA selected -> only IJ_Area for area ROI");

            // Limit to threshold must restrict both Area and intensity statistics
            int lo = 40, hi = 60, selectedPixels = 0;
            double selectedSum = 0.0;
            for (int y = 10; y < 20; y++) {
                for (int x = 10; x < 30; x++) {
                    int v = (x + 2 * y) % 256;
                    if (v >= lo && v <= hi) {
                        selectedPixels++;
                        selectedSum += v;
                    }
                }
            }
            bp.setThreshold(lo, hi, ImageProcessor.NO_LUT_UPDATE);
            Analyzer.setMeasurements(Measurements.AREA | Measurements.MEAN | Measurements.LIMIT);
            List<ParticleMeasurement> limited = ImageJMeasurementService.enrichForExport(imp, doc, base);
            Map<String, Double> lim = limited.get(0).imagejMeasurements;
            assertNear(selectedPixels * 0.25, lim.get("IJ_Area"), 0.001, "LIMIT restricts native Area to thresholded pixels");
            assertNear(selectedSum / selectedPixels, lim.get("IJ_Mean"), 0.001, "LIMIT restricts native Mean to thresholded pixels");
            assertNear(40.0, lim.get("IJ_MinThr"), 0.0, "Native MinThr column");
            assertNear(60.0, lim.get("IJ_MaxThr"), 0.0, "Native MaxThr column");
            assertNear(40.0, bp.getMinThreshold(), 0.0, "Source image threshold remains after thresholded export");
            bp.resetThreshold();

            // Display label + Invert Y coordinates
            Analyzer.setMeasurements(Measurements.AREA | Measurements.CENTROID | Measurements.LABELS | Measurements.INVERT_Y);
            List<ParticleMeasurement> labeled = ImageJMeasurementService.enrichForExport(imp, doc, base);
            ParticleMeasurement labPoly = labeled.get(0);
            assertTrue(labPoly.imagejLabel != null && labPoly.imagejLabel.contains("p1"), "Display label captured from native Analyzer: " + labPoly.imagejLabel);
            double invertedY = labPoly.imagejMeasurements.get("IJ_Y");
            double normalY = rich.get("IJ_Y");
            assertTrue(invertedY > normalY + 1.0, "Invert Y coordinates applied to native centroid Y");
            ResultsTable labelRt = CsvExporter.populateResultsTable(labeled, null);
            assertTrue(Arrays.asList(labelRt.getHeadings()).contains("IJ_Label"), "ResultsTable includes IJ_Label when LABELS selected");
            File labelCsv = new File(tmpDir, "native_label.csv");
            CsvExporter.exportParticlesCsv(labelCsv, labeled);
            String labelText = new String(Files.readAllBytes(labelCsv.toPath()), StandardCharsets.UTF_8);
            assertTrue(labelText.contains("IJ_Label") && labelText.contains("p1"), "CSV carries IJ_Label when LABELS selected");

            // Redirect To another image of the same size
            ByteProcessor redirectPixels = new ByteProcessor(120, 120);
            for (int y = 0; y < 120; y++) {
                for (int x = 0; x < 120; x++) {
                    redirectPixels.set(x, y, 200);
                }
            }
            ImagePlus redirectImp = new ImagePlus("redirect", redirectPixels);
            redirectImp.setCalibration(cal.copy());
            Analyzer.setRedirectImage(redirectImp);
            try {
                Analyzer.setMeasurements(Measurements.MEAN | Measurements.MIN_MAX);
                List<ParticleMeasurement> redirected = ImageJMeasurementService.enrichForExport(imp, doc, base);
                Map<String, Double> red = redirected.get(0).imagejMeasurements;
                assertNear(200.0, red.get("IJ_Mean"), 0.0, "Redirect sampling uses native redirected Mean");
                assertNear(200.0, red.get("IJ_Min"), 0.0, "Redirect sampling uses native redirected Min");
                assertNear(200.0, red.get("IJ_Max"), 0.0, "Redirect sampling uses native redirected Max");
                assertTrue(base.get(0).imagejMeasurements.isEmpty(), "Base rows remain untouched by redirect-aware enrichment");
            } finally {
                Analyzer.setRedirectImage(null);
            }
            // Stack position must come from the active source slice without mutating the source stack
            ImageStack stack = new ImageStack(40, 40);
            for (int s = 1; s <= 3; s++) {
                ByteProcessor slicePixels = new ByteProcessor(40, 40);
                for (int i = 0; i < 40 * 40; i++) {
                    slicePixels.set(i, 0, s * 10 + (i % 5));
                }
                stack.addSlice("s" + s, slicePixels);
            }
            ImagePlus stackImp = new ImagePlus("stack_native.tif", stack);
            stackImp.setSlice(2);
            AnnotationDocument stackDoc = new AnnotationDocument(single.getId());
            ManagedRoi stackRoi = ManagedRoi.fromRoi(new Roi(5, 5, 10, 10), single.getId(), "manual");
            stackRoi.setName("sr");
            stackDoc.addRoi(stackRoi);
            List<ParticleMeasurement> stackBase = MeasurementService.measureAll(stackImp, stackDoc, reg, DiameterMetric.MAX_FERET, "en");
            Analyzer.setMeasurements(Measurements.AREA | Measurements.MEAN | Measurements.STACK_POSITION
                    | Measurements.SCIENTIFIC_NOTATION | Measurements.NaN_EMPTY_CELLS | Measurements.LABELS);
            List<ParticleMeasurement> stackRows = ImageJMeasurementService.enrichForExport(stackImp, stackDoc, stackBase);
            Map<String, Double> stackNative = stackRows.get(0).imagejMeasurements;
            assertNear(100.0, stackNative.get("IJ_Area"), 0.001, "Native stack ROI area");
            assertNear(22.0, stackNative.get("IJ_Mean"), 0.001, "Native stack mean sampled from current slice 2");
            assertNear(2.0, stackNative.get("IJ_Slice"), 0.0, "Native STACK_POSITION reports current slice 2");
            assertEquals(2, stackImp.getCurrentSlice(), "Enrichment does not mutate source stack current slice");
            ResultsTable formattedRt = CsvExporter.populateResultsTable(stackRows, null);
            String formattedRow = formattedRt.getRowAsString(0);
            assertTrue(formattedRow.contains("1.000E2"), "Native scientific notation applied to ARM ResultsTable");
            assertTrue(stackRows.get(0).imagejLabel != null && stackRows.get(0).imagejLabel.contains("sr"), "Native stack label captured without moving source stack");
        } finally {
            Analyzer.setRedirectImage(null);
            Analyzer.setMeasurements(savedFlags);
        }
        assertEquals(savedSystemRows, Analyzer.getResultsTable().size(), "Native Results table still untouched after all modes");
        assertNear(50.0, base.get(0).area, 0.001, "Base ARM area immutable");
        assertEquals(base.get(0).maxFeret, ImageJMeasurementService.enrichForExport(imp, doc, base).get(0).maxFeret, "ARM fields stable after restoring native flags");
        deleteTree(tmpDir);
    }

    private static double minPairwiseDeltaE(List<String> hexColors) {
        double min = Double.POSITIVE_INFINITY;
        for (int i = 0; i < hexColors.size(); i++) {
            int rgbI = Integer.parseInt(hexColors.get(i).substring(1), 16);
            for (int j = 0; j < i; j++) {
                int rgbJ = Integer.parseInt(hexColors.get(j).substring(1), 16);
                double d = DistinctColorPalette.deltaE2000(rgbI, rgbJ);
                if (d < min) {
                    min = d;
                }
            }
        }
        return min;
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("ASSERTION FAILED: " + msg);
        }
        passed++;
    }

    private static void assertEquals(Object expected, Object actual, String msg) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError("ASSERTION FAILED: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
        }
        passed++;
    }

    private static void assertNear(double expected, double actual, double tol, String msg) {
        if (!Double.isFinite(actual) || Math.abs(expected - actual) > tol) {
            throw new AssertionError("ASSERTION FAILED: " + msg + " (expected=" + expected + ", actual=" + actual + ", tol=" + tol + ")");
        }
        passed++;
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) {
            return;
        }
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) {
                deleteTree(c);
            }
        }
        f.delete();
    }
}
