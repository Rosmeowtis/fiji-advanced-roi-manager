package io.imager.arm.model;

import java.awt.Color;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Editable morphology/class definition identified by an immutable UUIDv4.
 * Display names are resolved dynamically through the {@code i18n} map so
 * classes can be added, renamed, or localized without breaking existing ROI data.
 */
public class CategoryDefinition {
    private String id;
    private String key;
    private Map<String, String> i18n = new LinkedHashMap<String, String>();
    private String strokeHex = "#2563EB";
    private int fillAlpha = 64;
    private float strokeWidth = 2.0f;
    private int shortcutDigit = -1;
    private boolean visible = true;
    private int sortOrder = 0;
    private int ijGroupSlot = 0;

    public CategoryDefinition() {
    }

    public CategoryDefinition(String id,
                              String key,
                              Map<String, String> i18n,
                              String strokeHex,
                              int fillAlpha,
                              float strokeWidth,
                              int shortcutDigit,
                              boolean visible,
                              int sortOrder,
                              int ijGroupSlot) {
        this.id = isBlank(id) ? UUID.randomUUID().toString() : id.trim();
        this.key = key == null ? "" : key.trim();
        if (i18n != null) {
            this.i18n.putAll(i18n);
        }
        this.strokeHex = normalizeHex(strokeHex);
        this.fillAlpha = clampAlpha(fillAlpha);
        this.strokeWidth = strokeWidth > 0f ? strokeWidth : 2.0f;
        this.shortcutDigit = (shortcutDigit >= 0 && shortcutDigit <= 9) ? shortcutDigit : -1;
        this.visible = visible;
        this.sortOrder = sortOrder;
        this.ijGroupSlot = clampGroupSlot(ijGroupSlot);
    }

    public static CategoryDefinition createNew(String key,
                                               String zhName,
                                               String enName,
                                               String strokeHex,
                                               int shortcutDigit,
                                               int sortOrder,
                                               int ijGroupSlot) {
        Map<String, String> names = new LinkedHashMap<String, String>();
        if (!isBlank(zhName)) {
            names.put("zh-CN", zhName.trim());
        }
        if (!isBlank(enName)) {
            names.put("en", enName.trim());
        }
        return new CategoryDefinition(
                UUID.randomUUID().toString(),
                key,
                names,
                strokeHex,
                64,
                2.0f,
                shortcutDigit,
                true,
                sortOrder,
                ijGroupSlot
        );
    }

    public void ensureId() {
        if (isBlank(this.id)) {
            this.id = UUID.randomUUID().toString();
        }
        if (this.i18n == null) {
            this.i18n = new LinkedHashMap<String, String>();
        }
        this.strokeHex = normalizeHex(this.strokeHex);
        this.fillAlpha = clampAlpha(this.fillAlpha);
        if (this.strokeWidth <= 0f) {
            this.strokeWidth = 2.0f;
        }
        if (this.shortcutDigit < 0 || this.shortcutDigit > 9) {
            this.shortcutDigit = -1;
        }
        this.ijGroupSlot = clampGroupSlot(this.ijGroupSlot);
    }

    public String getId() {
        ensureId();
        return id;
    }

    public void setId(String id) {
        if (!isBlank(id)) {
            this.id = id.trim();
        }
    }

    public String getKey() {
        return key == null ? "" : key;
    }

    public void setKey(String key) {
        this.key = key == null ? "" : key.trim();
    }

    public Map<String, String> getI18n() {
        if (i18n == null) {
            i18n = new LinkedHashMap<String, String>();
        }
        return Collections.unmodifiableMap(i18n);
    }

    public void setI18n(Map<String, String> i18n) {
        this.i18n = new LinkedHashMap<String, String>();
        if (i18n != null) {
            for (Map.Entry<String, String> entry : i18n.entrySet()) {
                if (!isBlank(entry.getKey()) && !isBlank(entry.getValue())) {
                    this.i18n.put(entry.getKey().trim(), entry.getValue().trim());
                }
            }
        }
    }

    public void putLocalizedName(String localeTag, String name) {
        if (i18n == null) {
            i18n = new LinkedHashMap<String, String>();
        }
        if (isBlank(localeTag)) {
            return;
        }
        if (isBlank(name)) {
            i18n.remove(localeTag.trim());
        } else {
            i18n.put(localeTag.trim(), name.trim());
        }
    }

    /**
     * Resolves display name following:
     * exact locale -> language prefix match -> "en" -> first non-blank value -> key -> id prefix.
     */
    public String resolveDisplayName(String localeTag) {
        if (i18n != null && !i18n.isEmpty()) {
            if (!isBlank(localeTag)) {
                String normalized = localeTag.trim().replace('_', '-');
                for (Map.Entry<String, String> e : i18n.entrySet()) {
                    if (e.getKey() != null && e.getKey().replace('_', '-').equalsIgnoreCase(normalized)
                            && !isBlank(e.getValue())) {
                        return e.getValue().trim();
                    }
                }
                int dash = normalized.indexOf('-');
                String lang = (dash > 0 ? normalized.substring(0, dash) : normalized).toLowerCase();
                for (Map.Entry<String, String> e : i18n.entrySet()) {
                    if (e.getKey() != null && !isBlank(e.getValue())) {
                        String ek = e.getKey().replace('_', '-').toLowerCase();
                        if (ek.equals(lang) || ek.startsWith(lang + "-")) {
                            return e.getValue().trim();
                        }
                    }
                }
            }
            for (Map.Entry<String, String> e : i18n.entrySet()) {
                if (e.getKey() != null && e.getKey().equalsIgnoreCase("en") && !isBlank(e.getValue())) {
                    return e.getValue().trim();
                }
            }
            for (String v : i18n.values()) {
                if (!isBlank(v)) {
                    return v.trim();
                }
            }
        }
        if (!isBlank(key)) {
            return key.trim();
        }
        String safeId = getId();
        return safeId.length() >= 8 ? safeId.substring(0, 8) : safeId;
    }

    public String getStrokeHex() {
        return normalizeHex(strokeHex);
    }

    public void setStrokeHex(String strokeHex) {
        this.strokeHex = normalizeHex(strokeHex);
    }

    public Color getStrokeColor() {
        return parseColor(getStrokeHex());
    }

    public Color getFillColor(int alphaOverride) {
        Color c = getStrokeColor();
        return new Color(c.getRed(), c.getGreen(), c.getBlue(), clampAlpha(alphaOverride));
    }

    public int getFillAlpha() {
        return clampAlpha(fillAlpha);
    }

    public void setFillAlpha(int fillAlpha) {
        this.fillAlpha = clampAlpha(fillAlpha);
    }

    public float getStrokeWidth() {
        return strokeWidth > 0f ? strokeWidth : 2.0f;
    }

    public void setStrokeWidth(float strokeWidth) {
        this.strokeWidth = strokeWidth > 0f ? strokeWidth : 2.0f;
    }

    public int getShortcutDigit() {
        return shortcutDigit;
    }

    public void setShortcutDigit(int shortcutDigit) {
        this.shortcutDigit = (shortcutDigit >= 0 && shortcutDigit <= 9) ? shortcutDigit : -1;
    }

    public boolean isVisible() {
        return visible;
    }

    public void setVisible(boolean visible) {
        this.visible = visible;
    }

    public int getSortOrder() {
        return sortOrder;
    }

    public void setSortOrder(int sortOrder) {
        this.sortOrder = sortOrder;
    }

    public int getIjGroupSlot() {
        return clampGroupSlot(ijGroupSlot);
    }

    public void setIjGroupSlot(int ijGroupSlot) {
        this.ijGroupSlot = clampGroupSlot(ijGroupSlot);
    }

    public CategoryDefinition copy() {
        return new CategoryDefinition(
                getId(),
                getKey(),
                this.i18n,
                getStrokeHex(),
                getFillAlpha(),
                getStrokeWidth(),
                getShortcutDigit(),
                this.visible,
                this.sortOrder,
                getIjGroupSlot()
        );
    }

    public static Color parseColor(String hex) {
        String norm = normalizeHex(hex);
        try {
            return new Color(Integer.parseInt(norm.substring(1), 16));
        } catch (NumberFormatException ex) {
            return new Color(0x25, 0x63, 0xEB);
        }
    }

    public static String toHex(Color color) {
        if (color == null) {
            return "#2563EB";
        }
        return String.format("#%02X%02X%02X", color.getRed(), color.getGreen(), color.getBlue());
    }

    public static String normalizeHex(String hex) {
        if (isBlank(hex)) {
            return "#2563EB";
        }
        String s = hex.trim();
        if (s.startsWith("#")) {
            s = s.substring(1);
        }
        if (s.length() == 3) {
            s = "" + s.charAt(0) + s.charAt(0) + s.charAt(1) + s.charAt(1) + s.charAt(2) + s.charAt(2);
        }
        if (s.length() == 8) {
            s = s.substring(2);
        }
        if (s.length() != 6) {
            return "#2563EB";
        }
        for (int i = 0; i < 6; i++) {
            char ch = s.charAt(i);
            boolean valid = (ch >= '0' && ch <= '9')
                    || (ch >= 'a' && ch <= 'f')
                    || (ch >= 'A' && ch <= 'F');
            if (!valid) {
                return "#2563EB";
            }
        }
        return "#" + s.toUpperCase();
    }

    private static int clampAlpha(int alpha) {
        return Math.max(0, Math.min(255, alpha));
    }

    private static int clampGroupSlot(int slot) {
        if (slot < 0) {
            return 0;
        }
        return Math.min(255, slot);
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof CategoryDefinition)) {
            return false;
        }
        CategoryDefinition that = (CategoryDefinition) o;
        return Objects.equals(getId(), that.getId());
    }

    @Override
    public int hashCode() {
        return Objects.hash(getId());
    }
}
