package io.imager.arm.model;

import ij.gui.Roi;

import java.util.UUID;

/**
 * Wrapper associating an ImageJ {@link Roi} with a stable UID, category UUID,
 * display name, annotation source, and slice position.
 */
public class ManagedRoi {
    public static final String PROP_UID = "arm.uid";
    public static final String PROP_CATEGORY_UUID = "arm.category_uuid";
    public static final String PROP_SOURCE = "arm.source";

    private final String uid;
    private String categoryUuid;
    private String name;
    private String source;
    private int slicePosition;
    private Roi roi;

    public ManagedRoi(String uid, String categoryUuid, String name, String source, int slicePosition, Roi roi) {
        this.uid = isBlank(uid) ? UUID.randomUUID().toString() : uid.trim();
        this.categoryUuid = categoryUuid;
        this.name = isBlank(name) ? ("roi_" + this.uid.substring(0, Math.min(8, this.uid.length()))) : name.trim();
        this.source = isBlank(source) ? "manual" : source.trim();
        this.slicePosition = slicePosition;
        this.roi = roi;
    }

    public static ManagedRoi fromRoi(Roi roi, String fallbackCategoryUuid, String fallbackSource) {
        if (roi == null) {
            throw new IllegalArgumentException("Roi must not be null");
        }
        String uid = readUid(roi);
        if (isBlank(uid)) {
            uid = UUID.randomUUID().toString();
        }
        String catUuid = readCategoryUuid(roi);
        if (isBlank(catUuid)) {
            catUuid = fallbackCategoryUuid;
        }
        String src = readSource(roi);
        if (isBlank(src)) {
            if (roi.isLine()) {
                src = "line";
            } else {
                src = isBlank(fallbackSource) ? "manual" : fallbackSource;
            }
        }
        String roiName = roi.getName();
        if (isBlank(roiName)) {
            roiName = (roi.isLine() ? "line_" : "roi_") + uid.substring(0, 6);
        }
        return new ManagedRoi(uid, catUuid, roiName, src, roi.getPosition(), roi);
    }

    public static String readUid(Roi roi) {
        return roi == null ? null : nonEmpty(roi.getProperty(PROP_UID));
    }

    public static String readCategoryUuid(Roi roi) {
        return roi == null ? null : nonEmpty(roi.getProperty(PROP_CATEGORY_UUID));
    }

    public static String readSource(Roi roi) {
        return roi == null ? null : nonEmpty(roi.getProperty(PROP_SOURCE));
    }

    /**
     * Persists UID, category UUID, source, name, ImageJ group slot, and color onto the wrapped ROI.
     * Note: ImageJ's {@link Roi#setGroup(int)} overwrites stroke color with the default group color,
     * so stroke color is explicitly applied after {@code setGroup}.
     */
    public void syncMetadataToRoi(CategoryDefinition category) {
        if (roi == null) {
            return;
        }
        roi.setName(name);
        roi.setProperty(PROP_UID, uid);
        if (!isBlank(categoryUuid)) {
            roi.setProperty(PROP_CATEGORY_UUID, categoryUuid);
        }
        if (!isBlank(source)) {
            roi.setProperty(PROP_SOURCE, source);
        }
        if (slicePosition > 0) {
            roi.setPosition(slicePosition);
        }
        if (category != null) {
            roi.setGroup(category.getIjGroupSlot());
            roi.setStrokeColor(category.getStrokeColor());
        }
    }

    public String getUid() {
        return uid;
    }

    public String getCategoryUuid() {
        return categoryUuid;
    }

    public void setCategoryUuid(String categoryUuid) {
        this.categoryUuid = categoryUuid;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        if (!isBlank(name)) {
            this.name = name.trim();
            if (roi != null) {
                roi.setName(this.name);
            }
        }
    }

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        if (!isBlank(source)) {
            this.source = source.trim();
            if (roi != null) {
                roi.setProperty(PROP_SOURCE, this.source);
            }
        }
    }

    public int getSlicePosition() {
        return slicePosition;
    }

    public void setSlicePosition(int slicePosition) {
        this.slicePosition = slicePosition;
        if (roi != null && slicePosition > 0) {
            roi.setPosition(slicePosition);
        }
    }

    public Roi getRoi() {
        return roi;
    }

    public void setRoi(Roi roi) {
        this.roi = roi;
    }

    public String getRoiTypeLabel() {
        if (roi == null) {
            return "Unknown";
        }
        if (roi.getType() == Roi.LINE) {
            return "Line";
        }
        if (roi.isLine()) {
            return "Polyline";
        }
        if (roi.getType() == Roi.POLYGON || roi.getType() == Roi.FREEROI || roi.getType() == Roi.TRACED_ROI) {
            return "Polygon";
        }
        if (roi.getType() == Roi.RECTANGLE) {
            return "Rect";
        }
        if (roi.getType() == Roi.OVAL) {
            return "Oval";
        }
        return roi.getTypeAsString();
    }

    private static String nonEmpty(String s) {
        return isBlank(s) ? null : s.trim();
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }
}
