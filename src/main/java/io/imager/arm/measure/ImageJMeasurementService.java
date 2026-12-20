package io.imager.arm.measure;

import ij.ImagePlus;
import ij.ImageStack;
import ij.gui.Roi;
import ij.measure.Measurements;
import ij.measure.ResultsTable;
import ij.plugin.filter.Analyzer;
import ij.process.ImageProcessor;
import io.imager.arm.model.AnnotationDocument;
import io.imager.arm.model.ManagedRoi;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Adds the metrics selected in ImageJ's Analyze &gt; Set Measurements dialog to
 * ARM rows. Computation is delegated to ImageJ's own {@link Analyzer} on a
 * private, temporary image view so the live image, active ROI and Results
 * window are not modified.
 *
 * <p>Native columns are appended to the ARM schema with an {@code IJ_} prefix
 * (for example {@code IJ_Mean}, {@code IJ_Min}, {@code IJ_IntDen}). This keeps
 * ARM's fixed classification/Feret columns stable while honoring the native
 * flags, redirect image, threshold limitation, Y inversion, decimal places,
 * scientific notation and NaN-empty-cell settings.</p>
 */
public final class ImageJMeasurementService {
    public static final String COLUMN_PREFIX = "IJ_";
    public static final String LABEL_COLUMN = COLUMN_PREFIX + "Label";

    private ImageJMeasurementService() {
    }

    /**
     * Returns copies of {@code baseRows} carrying the native ImageJ columns
     * selected at the time of the call. Unmatched or null rows are preserved.
     */
    public static List<ParticleMeasurement> enrichForExport(ImagePlus source,
                                                             AnnotationDocument doc,
                                                             List<ParticleMeasurement> baseRows) {
        if (baseRows == null || baseRows.isEmpty()) {
            return baseRows == null ? Collections.<ParticleMeasurement>emptyList() : baseRows;
        }
        if (source == null || doc == null) {
            return baseRows;
        }
        Map<String, ManagedRoi> roisByUid = new HashMap<String, ManagedRoi>();
        for (ManagedRoi mr : doc.getRois()) {
            if (mr != null && mr.getUid() != null) {
                roisByUid.put(mr.getUid(), mr);
            }
        }
        int flags = Analyzer.getMeasurements();
        List<ParticleMeasurement> out = new ArrayList<ParticleMeasurement>(baseRows.size());
        ImagePlus view = null;
        try {
            view = createPrivateView(source);
            for (ParticleMeasurement pm : baseRows) {
                ManagedRoi mr = pm == null ? null : roisByUid.get(pm.roiUid);
                Roi roi = mr == null ? null : mr.getRoi();
                if (roi == null) {
                    out.add(pm);
                    continue;
                }
                NativeRow nativeRow = measureNative(view, roi, flags);
                if (nativeRow == null
                        || (nativeRow.numeric.isEmpty() && nativeRow.label == null)) {
                    out.add(pm);
                } else {
                    out.add(pm.withImageJMeasurements(nativeRow.numeric, nativeRow.label));
                }
            }
        } finally {
            if (view != null) {
                view.deleteRoi();
            }
        }
        return out;
    }

    private static ImagePlus createPrivateView(ImagePlus source) {
        ImagePlus view;
        if (source.getStackSize() > 1) {
            ImageStack originalStack = source.getStack();
            ImageStack copiedStack = new ImageStack(source.getWidth(), source.getHeight());
            for (int slice = 1; slice <= source.getStackSize(); slice++) {
                ImageProcessor originalSlice = originalStack.getProcessor(slice);
                ImageProcessor copiedSlice = originalSlice.duplicate();
                copiedSlice.resetRoi();
                if (originalSlice.getMinThreshold() != ImageProcessor.NO_THRESHOLD) {
                    copiedSlice.setThreshold(originalSlice.getMinThreshold(), originalSlice.getMaxThreshold(), ImageProcessor.NO_LUT_UPDATE);
                }
                copiedStack.addSlice(originalStack.getSliceLabel(slice), copiedSlice);
            }
            view = new ImagePlus(source.getTitle(), copiedStack);
            if (source.getCalibration() != null) {
                view.setCalibration(source.getCalibration().copy());
            }
            if (source.isHyperStack()) {
                view.setDimensions(source.getNChannels(), source.getNSlices(), source.getNFrames());
                view.setPosition(source.getC(), source.getZ(), source.getT());
            } else {
                view.setSlice(source.getCurrentSlice());
            }
        } else {
            ImageProcessor original = source.getProcessor();
            ImageProcessor copy = original.duplicate();
            copy.resetRoi();
            if (original.getMinThreshold() != ImageProcessor.NO_THRESHOLD) {
                copy.setThreshold(original.getMinThreshold(), original.getMaxThreshold(), ImageProcessor.NO_LUT_UPDATE);
            }
            view = new ImagePlus(source.getTitle(), copy);
            if (source.getCalibration() != null) {
                view.setCalibration(source.getCalibration().copy());
            }
        }
        return view;
    }

    private static NativeRow measureNative(ImagePlus view, Roi sourceRoi, int flags) {
        Roi roi = (Roi) sourceRoi.clone();
        roi.setImage(null);
        view.setRoi(roi);
        ResultsTable rt = new ResultsTable();
        Analyzer analyzer = new Analyzer(view, flags, rt);
        analyzer.measure();
        if (rt.size() == 0) {
            return null;
        }
        int row = 0;
        Map<String, Double> numeric = new LinkedHashMap<String, Double>();
        for (String heading : rt.getHeadings()) {
            if (heading == null || "Label".equals(heading)
                    || "Group".equals(heading) || "GroupName".equals(heading)) {
                continue;
            }
            double value = rt.getValue(heading, row);
            numeric.put(COLUMN_PREFIX + heading, value);
        }
        String label = null;
        if ((flags & Measurements.LABELS) != 0) {
            label = rt.getLabel(row);
        }
        view.deleteRoi();
        return new NativeRow(numeric, label);
    }

    private static final class NativeRow {
        final Map<String, Double> numeric;
        final String label;

        NativeRow(Map<String, Double> numeric, String label) {
            this.numeric = numeric;
            this.label = label;
        }
    }
}
