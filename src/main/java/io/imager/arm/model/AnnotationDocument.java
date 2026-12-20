package io.imager.arm.model;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Per-image annotation document storing managed ROIs, selection state,
 * display settings, solo/filter state, and batch undo/redo history.
 */
public class AnnotationDocument {
    public enum MarqueeMode {
        AUTO_DIRECTION,
        CONTAIN,
        INTERSECT
    }

    private interface HistoryCommand {
        void execute();
        void undo();
    }

    private static final int MAX_HISTORY = 200;

    private final List<ManagedRoi> rois = new ArrayList<ManagedRoi>();
    private final Map<String, ManagedRoi> byUid = new LinkedHashMap<String, ManagedRoi>();
    private final LinkedHashSet<String> selectedUids = new LinkedHashSet<String>();
    private final Deque<HistoryCommand> undoStack = new ArrayDeque<HistoryCommand>();
    private final Deque<HistoryCommand> redoStack = new ArrayDeque<HistoryCommand>();
    private final List<Runnable> listeners = new ArrayList<Runnable>();

    private String activeCategoryUuid;
    private String soloCategoryUuid;
    private int fillOpacityPercent = 25;
    private float strokeWidth = 2.0f;
    private boolean showLabels = false;
    private MarqueeMode marqueeMode = MarqueeMode.AUTO_DIRECTION;
    private boolean dirty = false;
    private int nextSequence = 1;

    public AnnotationDocument(String defaultCategoryUuid) {
        this.activeCategoryUuid = defaultCategoryUuid;
    }

    public void addChangeListener(Runnable listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeChangeListener(Runnable listener) {
        listeners.remove(listener);
    }

    private void fireChanged() {
        List<Runnable> snapshot = new ArrayList<Runnable>(listeners);
        for (Runnable r : snapshot) {
            r.run();
        }
    }

    public synchronized List<ManagedRoi> getRois() {
        return Collections.unmodifiableList(new ArrayList<ManagedRoi>(rois));
    }

    public synchronized ManagedRoi getByUid(String uid) {
        return uid == null ? null : byUid.get(uid);
    }

    public synchronized int size() {
        return rois.size();
    }

    public synchronized int countByCategory(String categoryUuid) {
        if (categoryUuid == null) {
            return 0;
        }
        int cnt = 0;
        for (ManagedRoi mr : rois) {
            if (categoryUuid.equals(mr.getCategoryUuid())) {
                cnt++;
            }
        }
        return cnt;
    }

    public synchronized String nextAutoName(String prefix) {
        String p = (prefix == null || prefix.trim().isEmpty()) ? "roi" : prefix.trim();
        return String.format("%s_%04d", p, nextSequence++);
    }

    public synchronized boolean isCategoryVisible(ManagedRoi mr, TaxonomyRegistry registry) {
        if (mr == null) {
            return false;
        }
        if (soloCategoryUuid != null && !soloCategoryUuid.equals(mr.getCategoryUuid())) {
            return false;
        }
        if (registry == null) {
            return true;
        }
        CategoryDefinition cat = registry.getById(mr.getCategoryUuid());
        return cat == null || cat.isVisible();
    }

    public synchronized void addRois(List<ManagedRoi> items) {
        if (items == null || items.isEmpty()) {
            return;
        }
        final List<ManagedRoi> toAdd = new ArrayList<ManagedRoi>();
        final List<Integer> indices = new ArrayList<Integer>();
        int idx = rois.size();
        for (ManagedRoi item : items) {
            if (item == null || byUid.containsKey(item.getUid())) {
                continue;
            }
            toAdd.add(item);
            indices.add(idx++);
        }
        if (toAdd.isEmpty()) {
            return;
        }
        HistoryCommand cmd = new HistoryCommand() {
            @Override
            public void execute() {
                for (ManagedRoi mr : toAdd) {
                    if (!byUid.containsKey(mr.getUid())) {
                        rois.add(mr);
                        byUid.put(mr.getUid(), mr);
                    }
                }
                dirty = true;
            }

            @Override
            public void undo() {
                for (ManagedRoi mr : toAdd) {
                    byUid.remove(mr.getUid());
                    rois.remove(mr);
                    selectedUids.remove(mr.getUid());
                }
                dirty = true;
            }
        };
        runCommand(cmd);
    }

    public synchronized void addRoi(ManagedRoi item) {
        if (item != null) {
            addRois(Collections.singletonList(item));
        }
    }

    public synchronized List<ManagedRoi> removeByUids(Collection<String> uids) {
        if (uids == null || uids.isEmpty()) {
            return Collections.emptyList();
        }
        final List<ManagedRoi> removedItems = new ArrayList<ManagedRoi>();
        final List<Integer> originalIndices = new ArrayList<Integer>();
        for (int i = 0; i < rois.size(); i++) {
            ManagedRoi mr = rois.get(i);
            if (uids.contains(mr.getUid())) {
                removedItems.add(mr);
                originalIndices.add(i);
            }
        }
        if (removedItems.isEmpty()) {
            return Collections.emptyList();
        }
        HistoryCommand cmd = new HistoryCommand() {
            @Override
            public void execute() {
                for (ManagedRoi mr : removedItems) {
                    byUid.remove(mr.getUid());
                    rois.remove(mr);
                    selectedUids.remove(mr.getUid());
                }
                dirty = true;
            }

            @Override
            public void undo() {
                for (int i = 0; i < removedItems.size(); i++) {
                    ManagedRoi mr = removedItems.get(i);
                    int targetIdx = Math.min(originalIndices.get(i), rois.size());
                    if (!byUid.containsKey(mr.getUid())) {
                        rois.add(targetIdx, mr);
                        byUid.put(mr.getUid(), mr);
                    }
                }
                dirty = true;
            }
        };
        runCommand(cmd);
        return removedItems;
    }

    public synchronized void reclassify(Collection<String> uids, final String newCategoryUuid) {
        if (uids == null || uids.isEmpty() || newCategoryUuid == null) {
            return;
        }
        final Map<String, String> previous = new LinkedHashMap<String, String>();
        for (String uid : uids) {
            ManagedRoi mr = byUid.get(uid);
            if (mr != null && !newCategoryUuid.equals(mr.getCategoryUuid())) {
                previous.put(uid, mr.getCategoryUuid());
            }
        }
        if (previous.isEmpty()) {
            return;
        }
        HistoryCommand cmd = new HistoryCommand() {
            @Override
            public void execute() {
                for (String uid : previous.keySet()) {
                    ManagedRoi mr = byUid.get(uid);
                    if (mr != null) {
                        mr.setCategoryUuid(newCategoryUuid);
                        if (mr.getRoi() != null) {
                            mr.getRoi().setProperty(ManagedRoi.PROP_CATEGORY_UUID, newCategoryUuid);
                        }
                    }
                }
                dirty = true;
            }

            @Override
            public void undo() {
                for (Map.Entry<String, String> e : previous.entrySet()) {
                    ManagedRoi mr = byUid.get(e.getKey());
                    if (mr != null) {
                        mr.setCategoryUuid(e.getValue());
                        if (mr.getRoi() != null) {
                            mr.getRoi().setProperty(ManagedRoi.PROP_CATEGORY_UUID, e.getValue());
                        }
                    }
                }
                dirty = true;
            }
        };
        runCommand(cmd);
    }

    public synchronized void renameRoi(final String uid, final String newName) {
        final ManagedRoi mr = byUid.get(uid);
        if (mr == null || newName == null || newName.trim().isEmpty()) {
            return;
        }
        final String trimmed = newName.trim();
        final String oldName = mr.getName();
        if (oldName.equals(trimmed)) {
            return;
        }
        HistoryCommand cmd = new HistoryCommand() {
            @Override
            public void execute() {
                mr.setName(trimmed);
                dirty = true;
            }

            @Override
            public void undo() {
                mr.setName(oldName);
                dirty = true;
            }
        };
        runCommand(cmd);
    }

    /**
     * Replaces document contents without pushing onto undo stack (used on sidecar load).
     */
    public synchronized void replaceAll(List<ManagedRoi> loaded) {
        rois.clear();
        byUid.clear();
        selectedUids.clear();
        undoStack.clear();
        redoStack.clear();
        if (loaded != null) {
            for (ManagedRoi mr : loaded) {
                if (mr != null && !byUid.containsKey(mr.getUid())) {
                    rois.add(mr);
                    byUid.put(mr.getUid(), mr);
                }
            }
        }
        nextSequence = rois.size() + 1;
        dirty = false;
        fireChanged();
    }

    public synchronized int reassignCategory(String fromUuid, String toUuid) {
        if (fromUuid == null || toUuid == null || fromUuid.equals(toUuid)) {
            return 0;
        }
        int changed = 0;
        for (ManagedRoi mr : rois) {
            if (fromUuid.equals(mr.getCategoryUuid())) {
                mr.setCategoryUuid(toUuid);
                if (mr.getRoi() != null) {
                    mr.getRoi().setProperty(ManagedRoi.PROP_CATEGORY_UUID, toUuid);
                }
                changed++;
            }
        }
        if (fromUuid.equals(activeCategoryUuid)) {
            activeCategoryUuid = toUuid;
        }
        if (fromUuid.equals(soloCategoryUuid)) {
            soloCategoryUuid = null;
        }
        if (changed > 0) {
            dirty = true;
            fireChanged();
        }
        return changed;
    }

    private void runCommand(HistoryCommand cmd) {
        cmd.execute();
        undoStack.push(cmd);
        while (undoStack.size() > MAX_HISTORY) {
            undoStack.removeLast();
        }
        redoStack.clear();
        fireChanged();
    }

    public synchronized boolean canUndo() {
        return !undoStack.isEmpty();
    }

    public synchronized boolean canRedo() {
        return !redoStack.isEmpty();
    }

    public synchronized boolean undo() {
        if (undoStack.isEmpty()) {
            return false;
        }
        HistoryCommand cmd = undoStack.pop();
        cmd.undo();
        redoStack.push(cmd);
        fireChanged();
        return true;
    }

    public synchronized boolean redo() {
        if (redoStack.isEmpty()) {
            return false;
        }
        HistoryCommand cmd = redoStack.pop();
        cmd.execute();
        undoStack.push(cmd);
        fireChanged();
        return true;
    }

    public synchronized Set<String> getSelectedUids() {
        return Collections.unmodifiableSet(new LinkedHashSet<String>(selectedUids));
    }

    public synchronized List<ManagedRoi> getSelectedRois() {
        List<ManagedRoi> list = new ArrayList<ManagedRoi>();
        for (String uid : selectedUids) {
            ManagedRoi mr = byUid.get(uid);
            if (mr != null) {
                list.add(mr);
            }
        }
        return list;
    }

    public synchronized boolean isSelected(String uid) {
        return uid != null && selectedUids.contains(uid);
    }

    public synchronized void selectOnly(Collection<String> uids) {
        selectedUids.clear();
        if (uids != null) {
            for (String uid : uids) {
                if (byUid.containsKey(uid)) {
                    selectedUids.add(uid);
                }
            }
        }
        fireChanged();
    }

    public synchronized void addToSelection(Collection<String> uids) {
        if (uids == null || uids.isEmpty()) {
            return;
        }
        boolean changed = false;
        for (String uid : uids) {
            if (byUid.containsKey(uid) && selectedUids.add(uid)) {
                changed = true;
            }
        }
        if (changed) {
            fireChanged();
        }
    }

    public synchronized void toggleSelection(Collection<String> uids) {
        if (uids == null || uids.isEmpty()) {
            return;
        }
        boolean changed = false;
        for (String uid : uids) {
            if (!byUid.containsKey(uid)) {
                continue;
            }
            if (selectedUids.contains(uid)) {
                selectedUids.remove(uid);
            } else {
                selectedUids.add(uid);
            }
            changed = true;
        }
        if (changed) {
            fireChanged();
        }
    }

    public synchronized void clearSelection() {
        if (!selectedUids.isEmpty()) {
            selectedUids.clear();
            fireChanged();
        }
    }

    public synchronized void selectAllVisible(TaxonomyRegistry registry) {
        selectedUids.clear();
        for (ManagedRoi mr : rois) {
            if (isCategoryVisible(mr, registry)) {
                selectedUids.add(mr.getUid());
            }
        }
        fireChanged();
    }

    public synchronized String getActiveCategoryUuid() {
        return activeCategoryUuid;
    }

    public synchronized void setActiveCategoryUuid(String activeCategoryUuid) {
        this.activeCategoryUuid = activeCategoryUuid;
        fireChanged();
    }

    public synchronized String getSoloCategoryUuid() {
        return soloCategoryUuid;
    }

    public synchronized void setSoloCategoryUuid(String soloCategoryUuid) {
        if ((this.soloCategoryUuid == null && soloCategoryUuid == null)
                || (this.soloCategoryUuid != null && this.soloCategoryUuid.equals(soloCategoryUuid))) {
            return;
        }
        this.soloCategoryUuid = soloCategoryUuid;
        fireChanged();
    }

    public synchronized int getFillOpacityPercent() {
        return fillOpacityPercent;
    }

    public synchronized void setFillOpacityPercent(int fillOpacityPercent) {
        int clamped = Math.max(0, Math.min(80, fillOpacityPercent));
        if (this.fillOpacityPercent != clamped) {
            this.fillOpacityPercent = clamped;
            fireChanged();
        }
    }

    public synchronized float getStrokeWidth() {
        return strokeWidth;
    }

    public synchronized void setStrokeWidth(float strokeWidth) {
        float clamped = Math.max(1.0f, Math.min(8.0f, strokeWidth));
        if (Math.abs(this.strokeWidth - clamped) > 0.01f) {
            this.strokeWidth = clamped;
            fireChanged();
        }
    }

    public synchronized boolean isShowLabels() {
        return showLabels;
    }

    public synchronized void setShowLabels(boolean showLabels) {
        if (this.showLabels != showLabels) {
            this.showLabels = showLabels;
            fireChanged();
        }
    }

    public synchronized MarqueeMode getMarqueeMode() {
        return marqueeMode;
    }

    public synchronized void setMarqueeMode(MarqueeMode marqueeMode) {
        if (marqueeMode != null && this.marqueeMode != marqueeMode) {
            this.marqueeMode = marqueeMode;
            fireChanged();
        }
    }

    public synchronized boolean isDirty() {
        return dirty;
    }

    public synchronized void setDirty(boolean dirty) {
        this.dirty = dirty;
    }
}
