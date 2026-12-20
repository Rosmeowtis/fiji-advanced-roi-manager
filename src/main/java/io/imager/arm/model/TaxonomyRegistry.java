package io.imager.arm.model;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import io.imager.arm.color.DistinctColorPalette;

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
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Manages user-configurable UUID + i18n category definitions persisted to JSON.
 */
public class TaxonomyRegistry {
    public static final int SCHEMA_VERSION = 1;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private final File configFile;
    private final List<CategoryDefinition> ordered = new ArrayList<CategoryDefinition>();
    private final Map<String, CategoryDefinition> byId = new LinkedHashMap<String, CategoryDefinition>();
    private final List<Runnable> listeners = new ArrayList<Runnable>();
    private String preferredLocale = "zh-CN";

    public TaxonomyRegistry() {
        this(resolveDefaultConfigFile());
    }

    public TaxonomyRegistry(File configFile) {
        this.configFile = configFile;
    }

    public static File resolveDefaultConfigFile() {
        File fijiDir = detectFijiDirectory();
        if (fijiDir != null) {
            File candidateDir = new File(fijiDir, "config" + File.separator + "advanced-roi-manager");
            if (candidateDir.exists() ? candidateDir.canWrite() : isParentWritable(candidateDir)) {
                return new File(candidateDir, "taxonomy.json");
            }
        }
        String userHome = System.getProperty("user.home", ".");
        return new File(userHome, ".fiji-advanced-roi-manager" + File.separator + "taxonomy.json");
    }

    private static File detectFijiDirectory() {
        String javaHome = System.getProperty("java.home");
        if (javaHome == null || javaHome.trim().isEmpty()) {
            return null;
        }
        File dir = new File(javaHome);
        String[] markers = new String[]{
                "fiji-windows-x64.exe",
                "ImageJ-win64.exe",
                "fiji-linux-x64",
                "ImageJ-linux64",
                "Contents/MacOS/fiji-macos-arm64",
                "Contents/MacOS/fiji-macos-x64"
        };
        while (dir != null) {
            for (String marker : markers) {
                if (new File(dir, marker).isFile()) {
                    return dir;
                }
            }
            dir = dir.getParentFile();
        }
        return null;
    }

    private static boolean isParentWritable(File targetDir) {
        File p = targetDir.getParentFile();
        while (p != null && !p.exists()) {
            p = p.getParentFile();
        }
        return p != null && p.canWrite();
    }

    public File getConfigFile() {
        return configFile;
    }

    public String getPreferredLocale() {
        return preferredLocale;
    }

    public void setPreferredLocale(String preferredLocale) {
        if (preferredLocale != null && !preferredLocale.trim().isEmpty()) {
            this.preferredLocale = preferredLocale.trim();
            notifyListeners();
        }
    }

    public void addChangeListener(Runnable listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void removeChangeListener(Runnable listener) {
        listeners.remove(listener);
    }

    private void notifyListeners() {
        List<Runnable> snapshot = new ArrayList<Runnable>(listeners);
        for (Runnable r : snapshot) {
            r.run();
        }
    }

    public synchronized void initDefaults() {
        ordered.clear();
        byId.clear();
        addInternal(CategoryDefinition.createNew(
                "single_crystal", "晶面单晶体", "Single Crystal", "#2563EB", 1, 10, 1));
        addInternal(CategoryDefinition.createNew(
                "flower_ball", "花球状多晶体", "Flower-Ball Polycrystal", "#EA580C", 2, 20, 2));
        addInternal(CategoryDefinition.createNew(
                "dendritic", "树枝状团聚", "Dendritic Agglomerate", "#9333EA", 3, 30, 3));
        addInternal(CategoryDefinition.createNew(
                "irregular", "不规则/卫星颗粒", "Irregular / Satellite", "#0D9488", 4, 40, 4));
        addInternal(CategoryDefinition.createNew(
                "unclassified", "未分类", "Unclassified", "#CA8A04", 0, 999, 5));
    }

    private void addInternal(CategoryDefinition def) {
        def.ensureId();
        if (byId.containsKey(def.getId())) {
            return;
        }
        byId.put(def.getId(), def);
        ordered.add(def);
    }

    private void sortCategories() {
        Collections.sort(ordered, new Comparator<CategoryDefinition>() {
            @Override
            public int compare(CategoryDefinition a, CategoryDefinition b) {
                int c = Integer.compare(a.getSortOrder(), b.getSortOrder());
                if (c != 0) {
                    return c;
                }
                return a.getId().compareTo(b.getId());
            }
        });
    }

    public synchronized List<CategoryDefinition> getAll() {
        return Collections.unmodifiableList(new ArrayList<CategoryDefinition>(ordered));
    }

    public synchronized List<CategoryDefinition> snapshotCopies() {
        List<CategoryDefinition> copies = new ArrayList<CategoryDefinition>(ordered.size());
        for (CategoryDefinition def : ordered) {
            copies.add(def.copy());
        }
        return copies;
    }

    public synchronized CategoryDefinition getById(String uuid) {
        if (uuid == null) {
            return null;
        }
        return byId.get(uuid);
    }

    public synchronized CategoryDefinition getByKey(String key) {
        if (key == null || key.trim().isEmpty()) {
            return null;
        }
        String k = key.trim();
        for (CategoryDefinition def : ordered) {
            if (k.equalsIgnoreCase(def.getKey())) {
                return def;
            }
        }
        return null;
    }

    public synchronized CategoryDefinition getByShortcut(int digit) {
        if (digit < 0 || digit > 9) {
            return null;
        }
        for (CategoryDefinition def : ordered) {
            if (def.getShortcutDigit() == digit) {
                return def;
            }
        }
        return null;
    }

    public synchronized CategoryDefinition getDefaultCategory() {
        CategoryDefinition unclassified = getByKey("unclassified");
        if (unclassified != null) {
            return unclassified;
        }
        if (!ordered.isEmpty()) {
            return ordered.get(0);
        }
        CategoryDefinition created = CategoryDefinition.createNew(
                "unclassified", "未分类", "Unclassified", "#CA8A04", 0, 999, 1);
        addInternal(created);
        return created;
    }

    public synchronized int nextGroupSlot() {
        boolean[] used = new boolean[256];
        for (CategoryDefinition def : ordered) {
            int slot = def.getIjGroupSlot();
            if (slot > 0 && slot < used.length) {
                used[slot] = true;
            }
        }
        for (int i = 1; i < used.length; i++) {
            if (!used[i]) {
                return i;
            }
        }
        return 1;
    }

    public synchronized CategoryDefinition addCategory(CategoryDefinition def) {
        if (def == null) {
            throw new IllegalArgumentException("CategoryDefinition must not be null");
        }
        CategoryDefinition copy = def.copy();
        copy.ensureId();
        if (copy.getIjGroupSlot() == 0) {
            copy.setIjGroupSlot(nextGroupSlot());
        }
        if (copy.getSortOrder() == 0) {
            int maxOrder = 0;
            for (CategoryDefinition existing : ordered) {
                if (existing.getSortOrder() > maxOrder && existing.getSortOrder() < 900) {
                    maxOrder = existing.getSortOrder();
                }
            }
            copy.setSortOrder(maxOrder + 10);
        }
        clearConflictingShortcut(copy.getId(), copy.getShortcutDigit());
        byId.put(copy.getId(), copy);
        ordered.add(copy);
        sortCategories();
        notifyListeners();
        return copy;
    }

    public synchronized void updateCategory(CategoryDefinition updated) {
        if (updated == null) {
            return;
        }
        String id = updated.getId();
        CategoryDefinition existing = byId.get(id);
        if (existing == null) {
            addCategory(updated);
            return;
        }
        clearConflictingShortcut(id, updated.getShortcutDigit());
        existing.setKey(updated.getKey());
        existing.setI18n(updated.getI18n());
        existing.setStrokeHex(updated.getStrokeHex());
        existing.setFillAlpha(updated.getFillAlpha());
        existing.setStrokeWidth(updated.getStrokeWidth());
        existing.setShortcutDigit(updated.getShortcutDigit());
        existing.setVisible(updated.isVisible());
        existing.setSortOrder(updated.getSortOrder());
        if (updated.getIjGroupSlot() > 0) {
            existing.setIjGroupSlot(updated.getIjGroupSlot());
        }
        sortCategories();
        notifyListeners();
    }

    /**
     * Reassigns every category a color from a deterministic, perceptually
     * maximally separated palette. Existing ROIs follow automatically because
     * overlay rendering resolves colors from the category UUID.
     */
    public synchronized DistinctColorPalette.Palette recolorAllCategories() {
        DistinctColorPalette.Palette palette = DistinctColorPalette.forCategoryCount(ordered.size());
        List<String> colors = palette.getColors();
        for (int i = 0; i < ordered.size() && i < colors.size(); i++) {
            ordered.get(i).setStrokeHex(colors.get(i));
        }
        notifyListeners();
        return palette;
    }

    public synchronized boolean removeCategory(String uuid) {
        if (uuid == null) {
            return false;
        }
        CategoryDefinition removed = byId.remove(uuid);
        if (removed == null) {
            return false;
        }
        ordered.remove(removed);
        if (ordered.isEmpty()) {
            addInternal(CategoryDefinition.createNew(
                    "unclassified", "未分类", "Unclassified", "#CA8A04", 0, 999, 1));
        }
        notifyListeners();
        return true;
    }

    public synchronized void setVisible(String uuid, boolean visible) {
        CategoryDefinition def = byId.get(uuid);
        if (def != null && def.isVisible() != visible) {
            def.setVisible(visible);
            notifyListeners();
        }
    }

    /**
     * Merges categories from an external snapshot (e.g. a colleague's sidecar JSON)
     * whose UUIDs are not yet present in this registry.
     *
     * @return newly added category copies
     */
    public synchronized List<CategoryDefinition> mergeMissingFromSnapshot(List<CategoryDefinition> snapshot) {
        List<CategoryDefinition> added = new ArrayList<CategoryDefinition>();
        if (snapshot == null || snapshot.isEmpty()) {
            return added;
        }
        for (CategoryDefinition def : snapshot) {
            if (def == null) {
                continue;
            }
            CategoryDefinition copy = def.copy();
            copy.ensureId();
            if (byId.containsKey(copy.getId())) {
                continue;
            }
            if (copy.getIjGroupSlot() == 0) {
                copy.setIjGroupSlot(nextGroupSlot());
            }
            if (copy.getShortcutDigit() >= 0 && getByShortcut(copy.getShortcutDigit()) != null) {
                copy.setShortcutDigit(-1);
            }
            byId.put(copy.getId(), copy);
            ordered.add(copy);
            added.add(copy.copy());
        }
        if (!added.isEmpty()) {
            sortCategories();
            notifyListeners();
        }
        return added;
    }

    private void clearConflictingShortcut(String keepId, int shortcutDigit) {
        if (shortcutDigit < 0 || shortcutDigit > 9) {
            return;
        }
        for (CategoryDefinition existing : ordered) {
            if (!existing.getId().equals(keepId) && existing.getShortcutDigit() == shortcutDigit) {
                existing.setShortcutDigit(-1);
            }
        }
    }

    public synchronized void load() throws IOException {
        if (configFile == null || !configFile.isFile()) {
            initDefaults();
            if (configFile != null) {
                try {
                    save();
                } catch (IOException ignored) {
                    // Keep in-memory defaults if config path is read-only.
                }
            }
            notifyListeners();
            return;
        }
        importFromFile(configFile, false);
    }

    public synchronized void loadOrInitDefaults() {
        try {
            load();
        } catch (IOException ex) {
            initDefaults();
            notifyListeners();
        }
    }

    public synchronized void save() throws IOException {
        if (configFile == null) {
            return;
        }
        exportToFile(configFile);
    }

    public synchronized void exportToFile(File file) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Failed to create directory: " + parent.getAbsolutePath());
        }
        TaxonomyFile payload = new TaxonomyFile();
        payload.schemaVersion = SCHEMA_VERSION;
        payload.preferredLocale = this.preferredLocale;
        payload.categories = snapshotCopies();
        try (Writer writer = new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8)) {
            GSON.toJson(payload, writer);
        }
    }

    public synchronized List<CategoryDefinition> importFromFile(File file, boolean merge) throws IOException {
        TaxonomyFile payload;
        try (Reader reader = new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8)) {
            payload = GSON.fromJson(reader, TaxonomyFile.class);
        }
        if (payload == null || payload.categories == null || payload.categories.isEmpty()) {
            if (!merge) {
                initDefaults();
                notifyListeners();
            }
            return Collections.emptyList();
        }
        if (merge) {
            return mergeMissingFromSnapshot(payload.categories);
        }
        ordered.clear();
        byId.clear();
        if (payload.preferredLocale != null && !payload.preferredLocale.trim().isEmpty()) {
            this.preferredLocale = payload.preferredLocale.trim();
        }
        for (CategoryDefinition def : payload.categories) {
            if (def != null) {
                CategoryDefinition copy = def.copy();
                copy.ensureId();
                addInternal(copy);
            }
        }
        if (ordered.isEmpty()) {
            initDefaults();
        } else {
            sortCategories();
        }
        notifyListeners();
        return snapshotCopies();
    }

    public static class TaxonomyFile {
        public int schemaVersion = SCHEMA_VERSION;
        public String preferredLocale = "zh-CN";
        public List<CategoryDefinition> categories = new ArrayList<CategoryDefinition>();
    }
}
