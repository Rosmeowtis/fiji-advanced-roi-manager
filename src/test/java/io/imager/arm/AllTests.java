package io.imager.arm;

import ij.ImagePlus;
import ij.gui.Line;
import ij.gui.PolygonRoi;
import ij.gui.Roi;
import ij.io.RoiEncoder;
import ij.measure.Calibration;
import ij.process.ByteProcessor;
import io.imager.arm.bridge.AdvancedRoiBridge;
import io.imager.arm.io.SidecarStorage;
import io.imager.arm.measure.CategorySummaryStats;
import io.imager.arm.measure.CsvExporter;
import io.imager.arm.measure.DiameterMetric;
import io.imager.arm.measure.MeasurementService;
import io.imager.arm.measure.ParticleMeasurement;
import io.imager.arm.model.AnnotationDocument;
import io.imager.arm.model.CategoryDefinition;
import io.imager.arm.model.ManagedRoi;
import io.imager.arm.model.TaxonomyRegistry;
import io.imager.arm.render.RoiHitTester;

import java.awt.geom.Rectangle2D;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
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
