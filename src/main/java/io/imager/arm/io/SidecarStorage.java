package io.imager.arm.io;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import ij.ImagePlus;
import ij.gui.Roi;
import ij.io.FileInfo;
import ij.io.RoiDecoder;
import ij.io.RoiEncoder;
import ij.measure.Calibration;
import io.imager.arm.measure.MeasurementService;
import io.imager.arm.model.AnnotationDocument;
import io.imager.arm.model.CategoryDefinition;
import io.imager.arm.model.ManagedRoi;
import io.imager.arm.model.TaxonomyRegistry;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Sidecar persistence storing vanilla-compatible {@code .rois.zip} geometry plus
 * {@code .semroi.json} carrying UUID + i18n category snapshots and document settings.
 */
public final class SidecarStorage {
    public static final int SCHEMA_VERSION = 1;
    public static final String ZIP_SUFFIX = ".rois.zip";
    public static final String JSON_SUFFIX = ".semroi.json";

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private SidecarStorage() {
    }

    public static File resolveZipFile(ImagePlus imp) {
        return resolveSidecar(imp, ZIP_SUFFIX);
    }

    public static File resolveJsonFile(ImagePlus imp) {
        return resolveSidecar(imp, JSON_SUFFIX);
    }

    public static String getImageStem(ImagePlus imp) {
        if (imp == null) {
            return "image";
        }
        FileInfo fi = imp.getOriginalFileInfo();
        String name = (fi != null && fi.fileName != null && !fi.fileName.trim().isEmpty())
                ? fi.fileName
                : imp.getTitle();
        return stripExtension(name);
    }

    private static File resolveSidecar(ImagePlus imp, String suffix) {
        if (imp == null) {
            return null;
        }
        FileInfo fi = imp.getOriginalFileInfo();
        if (fi == null || fi.directory == null || fi.directory.trim().isEmpty()) {
            return null;
        }
        return new File(fi.directory, getImageStem(imp) + suffix);
    }

    private static String stripExtension(String name) {
        if (name == null || name.trim().isEmpty()) {
            return "image";
        }
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            return name.substring(0, dot);
        }
        return name;
    }

    public static void save(ImagePlus imp,
                            AnnotationDocument doc,
                            TaxonomyRegistry registry,
                            File zipFile,
                            File jsonFile) throws IOException {
        if (doc == null || registry == null) {
            throw new IllegalArgumentException("Document and registry must not be null");
        }
        ensureParent(zipFile);
        ensureParent(jsonFile);

        List<ManagedRoi> rois = doc.getRois();
        SidecarJson payload = new SidecarJson();
        payload.schemaVersion = SCHEMA_VERSION;
        payload.imageTitle = imp != null ? imp.getTitle() : "";
        if (imp != null) {
            payload.imageWidth = imp.getWidth();
            payload.imageHeight = imp.getHeight();
            Calibration cal = imp.getCalibration();
            if (cal != null) {
                payload.calibration = new CalibrationSnapshot();
                payload.calibration.pixelWidth = cal.pixelWidth;
                payload.calibration.pixelHeight = cal.pixelHeight;
                payload.calibration.unit = MeasurementService.safeUnit(cal);
            }
        }
        payload.renderSettings = new RenderSettingsSnapshot();
        payload.renderSettings.fillOpacityPercent = doc.getFillOpacityPercent();
        payload.renderSettings.strokeWidth = doc.getStrokeWidth();
        payload.renderSettings.showLabels = doc.isShowLabels();
        payload.renderSettings.marqueeMode = doc.getMarqueeMode().name();
        payload.categories = registry.snapshotCopies();

        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(zipFile))) {
            int idx = 1;
            for (ManagedRoi mr : rois) {
                Roi roi = mr.getRoi();
                if (roi == null) {
                    continue;
                }
                CategoryDefinition cat = registry.getById(mr.getCategoryUuid());
                if (cat == null) {
                    cat = registry.getDefaultCategory();
                }
                mr.syncMetadataToRoi(cat);
                byte[] bytes = RoiEncoder.saveAsByteArray(roi);
                if (bytes == null) {
                    continue;
                }
                String entryName = String.format("%04d_%s.roi", idx++, safeEntrySlug(mr.getName()));
                ZipEntry entry = new ZipEntry(entryName);
                zos.putNextEntry(entry);
                zos.write(bytes);
                zos.closeEntry();

                RoiMetaEntry meta = new RoiMetaEntry();
                meta.entryName = entryName;
                meta.uid = mr.getUid();
                meta.name = mr.getName();
                meta.categoryUuid = mr.getCategoryUuid();
                meta.source = mr.getSource();
                meta.slicePosition = mr.getSlicePosition();
                meta.roiType = mr.getRoiTypeLabel();
                payload.rois.add(meta);
            }
        }

        try (Writer writer = new OutputStreamWriter(new FileOutputStream(jsonFile), StandardCharsets.UTF_8)) {
            GSON.toJson(payload, writer);
        }
        doc.setDirty(false);
    }

    public static LoadResult load(File zipFile, File jsonFile, TaxonomyRegistry registry) throws IOException {
        if (registry == null) {
            throw new IllegalArgumentException("Registry must not be null");
        }
        SidecarJson payload = null;
        List<CategoryDefinition> merged = Collections.emptyList();
        if (jsonFile != null && jsonFile.isFile()) {
            try (Reader reader = new InputStreamReader(new FileInputStream(jsonFile), StandardCharsets.UTF_8)) {
                payload = GSON.fromJson(reader, SidecarJson.class);
            }
            if (payload != null && payload.categories != null) {
                merged = registry.mergeMissingFromSnapshot(payload.categories);
            }
        }

        Map<String, RoiMetaEntry> metaByEntry = new LinkedHashMap<String, RoiMetaEntry>();
        if (payload != null && payload.rois != null) {
            for (RoiMetaEntry meta : payload.rois) {
                if (meta != null && meta.entryName != null) {
                    metaByEntry.put(meta.entryName, meta);
                }
            }
        }

        List<ManagedRoi> loadedRois = new ArrayList<ManagedRoi>();
        String defaultUuid = registry.getDefaultCategory().getId();
        if (zipFile != null && zipFile.isFile()) {
            try (ZipInputStream zis = new ZipInputStream(new FileInputStream(zipFile))) {
                ZipEntry entry;
                while ((entry = zis.getNextEntry()) != null) {
                    if (entry.isDirectory()) {
                        continue;
                    }
                    String entryName = entry.getName();
                    byte[] bytes = readAllBytes(zis);
                    zis.closeEntry();
                    String baseName = entryName.endsWith(".roi")
                            ? entryName.substring(0, entryName.length() - 4)
                            : entryName;
                    RoiDecoder decoder = new RoiDecoder(bytes, baseName);
                    Roi roi = decoder.getRoi();
                    if (roi == null) {
                        continue;
                    }
                    RoiMetaEntry meta = metaByEntry.get(entryName);
                    String uid = meta != null && !isBlank(meta.uid) ? meta.uid : ManagedRoi.readUid(roi);
                    String catUuid = meta != null && !isBlank(meta.categoryUuid)
                            ? meta.categoryUuid
                            : ManagedRoi.readCategoryUuid(roi);
                    if (isBlank(catUuid) || registry.getById(catUuid) == null) {
                        catUuid = defaultUuid;
                    }
                    String name = meta != null && !isBlank(meta.name) ? meta.name : roi.getName();
                    String source = meta != null && !isBlank(meta.source) ? meta.source : ManagedRoi.readSource(roi);
                    int slicePos = meta != null ? meta.slicePosition : roi.getPosition();

                    ManagedRoi mr = new ManagedRoi(uid, catUuid, name, source, slicePos, roi);
                    mr.syncMetadataToRoi(registry.getById(catUuid));
                    loadedRois.add(mr);
                }
            }
        }

        return new LoadResult(loadedRois, merged, payload);
    }

    private static byte[] readAllBytes(ZipInputStream zis) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(4096);
        byte[] buf = new byte[4096];
        int n;
        while ((n = zis.read(buf)) >= 0) {
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static String safeEntrySlug(String name) {
        if (isBlank(name)) {
            return "roi";
        }
        String cleaned = name.replaceAll("[^A-Za-z0-9._-]+", "_");
        return cleaned.isEmpty() ? "roi" : cleaned;
    }

    private static void ensureParent(File file) throws IOException {
        if (file == null) {
            return;
        }
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Failed to create directory: " + parent.getAbsolutePath());
        }
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }

    public static class LoadResult {
        public final List<ManagedRoi> rois;
        public final List<CategoryDefinition> newlyDiscoveredCategories;
        public final SidecarJson metadata;

        public LoadResult(List<ManagedRoi> rois,
                          List<CategoryDefinition> newlyDiscoveredCategories,
                          SidecarJson metadata) {
            this.rois = rois;
            this.newlyDiscoveredCategories = newlyDiscoveredCategories;
            this.metadata = metadata;
        }
    }

    public static class SidecarJson {
        public int schemaVersion = SCHEMA_VERSION;
        public String imageTitle = "";
        public int imageWidth;
        public int imageHeight;
        public CalibrationSnapshot calibration;
        public RenderSettingsSnapshot renderSettings;
        public List<CategoryDefinition> categories = new ArrayList<CategoryDefinition>();
        public List<RoiMetaEntry> rois = new ArrayList<RoiMetaEntry>();
    }

    public static class CalibrationSnapshot {
        public double pixelWidth;
        public double pixelHeight;
        public String unit = "px";
    }

    public static class RenderSettingsSnapshot {
        public int fillOpacityPercent = 25;
        public float strokeWidth = 2.0f;
        public boolean showLabels = false;
        public String marqueeMode = AnnotationDocument.MarqueeMode.AUTO_DIRECTION.name();
    }

    public static class RoiMetaEntry {
        public String entryName;
        public String uid;
        public String name;
        public String categoryUuid;
        public String source;
        public int slicePosition;
        public String roiType;
    }
}
