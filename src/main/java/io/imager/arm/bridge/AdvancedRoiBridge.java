package io.imager.arm.bridge;

import ij.ImagePlus;
import ij.gui.Roi;

import javax.swing.SwingUtilities;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Public static bridge using only JDK and ImageJ types so external plugins
 * (such as SAMJ-IJ) can push/remove/query ROIs via reflection without a
 * compile-time dependency on {@code fiji-advanced-roi-manager}.
 */
public final class AdvancedRoiBridge {
    /**
     * Controller implemented by the live manager UI (or headless test harness).
     */
    public interface BridgeHandler {
        boolean isActiveFor(ImagePlus imp);
        List<String> addRois(ImagePlus imp, List<Roi> rois, String source);
        int removeRoisByUid(ImagePlus imp, List<String> uids);
        List<Roi> getRois(ImagePlus imp);
        String getActiveCategoryUuid(ImagePlus imp);
    }

    private static volatile BridgeHandler handler;

    private AdvancedRoiBridge() {
    }

    public static void setHandler(BridgeHandler bridgeHandler) {
        handler = bridgeHandler;
    }

    public static BridgeHandler getHandler() {
        return handler;
    }

    public static boolean isAvailable() {
        return handler != null;
    }

    public static boolean isActiveFor(ImagePlus imp) {
        BridgeHandler h = handler;
        return h != null && imp != null && h.isActiveFor(imp);
    }

    /**
     * Adds ROIs generated externally (e.g. by SAMJ) into the manager for {@code imp}.
     * Marshals safely onto the Swing EDT when invoked from background threads.
     *
     * @return UIDs assigned to the added ROIs (empty if handler unavailable or failed)
     */
    public static List<String> addRois(final ImagePlus imp, final List<Roi> rois, final String source) {
        final BridgeHandler h = handler;
        if (h == null || imp == null || rois == null || rois.isEmpty()) {
            return Collections.emptyList();
        }
        if (SwingUtilities.isEventDispatchThread()) {
            return h.addRois(imp, rois, source);
        }
        final AtomicReference<List<String>> holder = new AtomicReference<List<String>>();
        try {
            SwingUtilities.invokeAndWait(new Runnable() {
                @Override
                public void run() {
                    holder.set(h.addRois(imp, rois, source));
                }
            });
            List<String> res = holder.get();
            return res != null ? res : Collections.<String>emptyList();
        } catch (Exception ex) {
            SwingUtilities.invokeLater(new Runnable() {
                @Override
                public void run() {
                    h.addRois(imp, rois, source);
                }
            });
            return Collections.emptyList();
        }
    }

    public static int removeRoisByUid(final ImagePlus imp, final List<String> uids) {
        final BridgeHandler h = handler;
        if (h == null || imp == null || uids == null || uids.isEmpty()) {
            return 0;
        }
        if (SwingUtilities.isEventDispatchThread()) {
            return h.removeRoisByUid(imp, uids);
        }
        final AtomicInteger holder = new AtomicInteger(0);
        try {
            SwingUtilities.invokeAndWait(new Runnable() {
                @Override
                public void run() {
                    holder.set(h.removeRoisByUid(imp, uids));
                }
            });
            return holder.get();
        } catch (Exception ex) {
            SwingUtilities.invokeLater(new Runnable() {
                @Override
                public void run() {
                    h.removeRoisByUid(imp, uids);
                }
            });
            return 0;
        }
    }

    public static List<Roi> getRois(ImagePlus imp) {
        BridgeHandler h = handler;
        if (h == null || imp == null) {
            return Collections.emptyList();
        }
        List<Roi> rois = h.getRois(imp);
        return rois != null ? rois : Collections.<Roi>emptyList();
    }

    public static String getActiveCategoryUuid(ImagePlus imp) {
        BridgeHandler h = handler;
        if (h == null || imp == null) {
            return null;
        }
        return h.getActiveCategoryUuid(imp);
    }
}
