package io.imager.arm.measure;

/**
 * Primary diameter metric mapped for contour (area) ROIs.
 * Line ROIs always map their calibrated {@code Length} to {@code Diameter}.
 */
public enum DiameterMetric {
    MAX_FERET("MaxFeret"),
    ECD("ECD"),
    MIN_FERET("MinFeret");

    private final String label;

    DiameterMetric(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }

    @Override
    public String toString() {
        return label;
    }
}
