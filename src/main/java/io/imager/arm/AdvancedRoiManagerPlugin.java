package io.imager.arm;

import ij.plugin.PlugIn;
import io.imager.arm.tool.RoiSelectTool;
import io.imager.arm.ui.AdvancedRoiManagerFrame;

/**
 * ImageJ / Fiji plugin entry point for the Advanced ROI Manager.
 */
public class AdvancedRoiManagerPlugin implements PlugIn {
    @Override
    public void run(String arg) {
        AdvancedRoiManagerFrame.openOrFocus();
        RoiSelectTool.ensureInstalledAndSelected();
    }
}
