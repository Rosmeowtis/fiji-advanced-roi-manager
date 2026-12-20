package io.imager.arm.ui;

import io.imager.arm.model.CategoryDefinition;
import io.imager.arm.model.TaxonomyRegistry;

import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JColorChooser;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SpinnerNumberModel;
import javax.swing.event.ListSelectionEvent;
import javax.swing.event.ListSelectionListener;
import javax.swing.table.DefaultTableModel;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Frame;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.io.File;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Dialog for creating, editing, deleting, localizing (UUID + i18n),
 * importing, and exporting {@link CategoryDefinition} entries.
 */
public class CategoryEditorDialog extends JDialog {
    private static final long serialVersionUID = 1L;

    public interface OnCategoryRemoved {
        void onRemoved(String removedUuid, String fallbackUuid);
    }

    private final TaxonomyRegistry registry;
    private final OnCategoryRemoved onCategoryRemoved;

    private final DefaultListModel<CategoryItem> listModel = new DefaultListModel<CategoryItem>();
    private final JList<CategoryItem> categoryList = new JList<CategoryItem>(listModel);

    private final JTextField uuidField = new JTextField();
    private final JTextField keyField = new JTextField();
    private final JButton colorButton = new JButton("   ");
    private final JSpinner shortcutSpinner = new JSpinner(new SpinnerNumberModel(-1, -1, 9, 1));
    private final JSpinner orderSpinner = new JSpinner(new SpinnerNumberModel(10, 0, 9999, 10));
    private final JCheckBox visibleBox = new JCheckBox("Visible", true);
    private final DefaultTableModel i18nModel = new DefaultTableModel(new String[]{"Locale", "Display Name"}, 0);
    private final JTable i18nTable = new JTable(i18nModel);

    private CategoryDefinition editingCopy;
    private Color currentColor = new Color(0x25, 0x63, 0xEB);
    private boolean loadingSelection = false;

    public CategoryEditorDialog(Frame owner, TaxonomyRegistry registry, OnCategoryRemoved onCategoryRemoved) {
        super(owner, "Manage Morphology Categories (UUID + i18n)", true);
        this.registry = registry;
        this.onCategoryRemoved = onCategoryRemoved;
        buildUi();
        reloadList(null);
        setSize(760, 480);
        setLocationRelativeTo(owner);
    }

    private void buildUi() {
        setLayout(new BorderLayout(8, 8));

        // Left: list of categories + add/delete/import/export
        JPanel leftPanel = new JPanel(new BorderLayout(4, 4));
        leftPanel.setBorder(BorderFactory.createTitledBorder("Categories"));
        leftPanel.setPreferredSize(new Dimension(240, 400));
        categoryList.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        categoryList.addListSelectionListener(new ListSelectionListener() {
            @Override
            public void valueChanged(ListSelectionEvent e) {
                if (!e.getValueIsAdjusting() && !loadingSelection) {
                    CategoryItem sel = categoryList.getSelectedValue();
                    loadIntoEditor(sel != null ? sel.def : null);
                }
            }
        });
        leftPanel.add(new JScrollPane(categoryList), BorderLayout.CENTER);

        JPanel leftBtns = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        JButton addBtn = new JButton("+ Add");
        addBtn.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                CategoryDefinition created = CategoryDefinition.createNew(
                        "new_class", "新形貌类别", "New Morphology", "#0284C7", -1, 0, registry.nextGroupSlot());
                CategoryDefinition stored = registry.addCategory(created);
                reloadList(stored.getId());
            }
        });
        JButton delBtn = new JButton("Delete");
        delBtn.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                deleteSelected();
            }
        });
        leftBtns.add(addBtn);
        leftBtns.add(delBtn);

        JPanel ioBtns = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        JButton importBtn = new JButton("Import JSON...");
        importBtn.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                importTaxonomy();
            }
        });
        JButton exportBtn = new JButton("Export JSON...");
        exportBtn.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                exportTaxonomy();
            }
        });
        ioBtns.add(importBtn);
        ioBtns.add(exportBtn);

        JPanel leftBottom = new JPanel(new BorderLayout());
        leftBottom.add(leftBtns, BorderLayout.NORTH);
        leftBottom.add(ioBtns, BorderLayout.SOUTH);
        leftPanel.add(leftBottom, BorderLayout.SOUTH);

        // Right: form editor
        JPanel rightPanel = new JPanel(new BorderLayout(6, 6));
        rightPanel.setBorder(BorderFactory.createTitledBorder("Definition"));

        JPanel form = new JPanel(new GridBagLayout());
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.insets = new Insets(4, 4, 4, 4);
        gbc.fill = GridBagConstraints.HORIZONTAL;
        gbc.anchor = GridBagConstraints.WEST;

        uuidField.setEditable(false);
        addFormRow(form, gbc, 0, "UUID (immutable):", uuidField);
        addFormRow(form, gbc, 1, "Key (slug):", keyField);

        colorButton.setOpaque(true);
        colorButton.setBackground(currentColor);
        colorButton.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                Color chosen = JColorChooser.showDialog(CategoryEditorDialog.this, "Pick Stroke/Overlay Color", currentColor);
                if (chosen != null) {
                    currentColor = chosen;
                    colorButton.setBackground(chosen);
                }
            }
        });
        JPanel styleRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        styleRow.add(colorButton);
        styleRow.add(new JLabel("Shortcut (0-9, -1=none):"));
        styleRow.add(shortcutSpinner);
        styleRow.add(new JLabel("Sort:"));
        styleRow.add(orderSpinner);
        styleRow.add(visibleBox);
        addFormRow(form, gbc, 2, "Style & Key:", styleRow);

        rightPanel.add(form, BorderLayout.NORTH);

        JPanel i18nPanel = new JPanel(new BorderLayout(4, 4));
        i18nPanel.setBorder(BorderFactory.createTitledBorder("Localized Names (i18n)"));
        i18nPanel.add(new JScrollPane(i18nTable), BorderLayout.CENTER);

        JPanel i18nBtns = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        JButton addLangBtn = new JButton("+ Locale");
        addLangBtn.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                i18nModel.addRow(new Object[]{"en", ""});
            }
        });
        JButton rmLangBtn = new JButton("- Locale");
        rmLangBtn.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                stopTableEditing();
                int row = i18nTable.getSelectedRow();
                if (row >= 0) {
                    i18nModel.removeRow(row);
                }
            }
        });
        JButton applyBtn = new JButton("Apply Changes");
        applyBtn.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                applyChanges();
            }
        });
        i18nBtns.add(addLangBtn);
        i18nBtns.add(rmLangBtn);
        i18nBtns.add(applyBtn);
        i18nPanel.add(i18nBtns, BorderLayout.SOUTH);

        rightPanel.add(i18nPanel, BorderLayout.CENTER);

        JPanel footer = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 6));
        JButton closeBtn = new JButton("Save & Close");
        closeBtn.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                applyChanges();
                try {
                    registry.save();
                } catch (IOException ex) {
                    JOptionPane.showMessageDialog(CategoryEditorDialog.this,
                            "Failed to save taxonomy.json: " + ex.getMessage(),
                            "Save Error", JOptionPane.ERROR_MESSAGE);
                }
                dispose();
            }
        });
        footer.add(closeBtn);

        add(leftPanel, BorderLayout.WEST);
        add(rightPanel, BorderLayout.CENTER);
        add(footer, BorderLayout.SOUTH);
    }

    private void addFormRow(JPanel panel, GridBagConstraints gbc, int row, String label, java.awt.Component comp) {
        gbc.gridx = 0;
        gbc.gridy = row;
        gbc.weightx = 0.0;
        panel.add(new JLabel(label), gbc);
        gbc.gridx = 1;
        gbc.weightx = 1.0;
        panel.add(comp, gbc);
    }

    private void reloadList(String selectUuid) {
        loadingSelection = true;
        try {
            listModel.clear();
            int targetIdx = 0;
            List<CategoryDefinition> all = registry.getAll();
            for (int i = 0; i < all.size(); i++) {
                CategoryDefinition def = all.get(i);
                listModel.addElement(new CategoryItem(def, registry.getPreferredLocale()));
                if (selectUuid != null && selectUuid.equals(def.getId())) {
                    targetIdx = i;
                }
            }
            if (!listModel.isEmpty()) {
                categoryList.setSelectedIndex(targetIdx);
                loadIntoEditor(listModel.get(targetIdx).def);
            } else {
                loadIntoEditor(null);
            }
        } finally {
            loadingSelection = false;
        }
    }

    private void loadIntoEditor(CategoryDefinition def) {
        i18nModel.setRowCount(0);
        if (def == null) {
            editingCopy = null;
            uuidField.setText("");
            keyField.setText("");
            return;
        }
        editingCopy = def.copy();
        uuidField.setText(editingCopy.getId());
        keyField.setText(editingCopy.getKey());
        currentColor = editingCopy.getStrokeColor();
        colorButton.setBackground(currentColor);
        shortcutSpinner.setValue(editingCopy.getShortcutDigit());
        orderSpinner.setValue(editingCopy.getSortOrder());
        visibleBox.setSelected(editingCopy.isVisible());
        for (Map.Entry<String, String> e : editingCopy.getI18n().entrySet()) {
            i18nModel.addRow(new Object[]{e.getKey(), e.getValue()});
        }
    }

    private void applyChanges() {
        if (editingCopy == null) {
            return;
        }
        stopTableEditing();
        editingCopy.setKey(keyField.getText());
        editingCopy.setStrokeHex(CategoryDefinition.toHex(currentColor));
        editingCopy.setShortcutDigit(((Number) shortcutSpinner.getValue()).intValue());
        editingCopy.setSortOrder(((Number) orderSpinner.getValue()).intValue());
        editingCopy.setVisible(visibleBox.isSelected());

        Map<String, String> names = new LinkedHashMap<String, String>();
        for (int r = 0; r < i18nModel.getRowCount(); r++) {
            Object loc = i18nModel.getValueAt(r, 0);
            Object val = i18nModel.getValueAt(r, 1);
            if (loc != null && val != null) {
                String ls = loc.toString().trim();
                String vs = val.toString().trim();
                if (!ls.isEmpty() && !vs.isEmpty()) {
                    names.put(ls, vs);
                }
            }
        }
        editingCopy.setI18n(names);
        registry.updateCategory(editingCopy);
        reloadList(editingCopy.getId());
    }

    private void deleteSelected() {
        CategoryItem sel = categoryList.getSelectedValue();
        if (sel == null) {
            return;
        }
        if (registry.getAll().size() <= 1) {
            JOptionPane.showMessageDialog(this, "At least one category must remain.", "Notice", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        String removedUuid = sel.def.getId();
        int choice = JOptionPane.showConfirmDialog(this,
                "Delete category '" + sel.def.resolveDisplayName(registry.getPreferredLocale()) + "'?\n"
                        + "Existing ROIs in this category will be reassigned to the default category.",
                "Confirm Delete", JOptionPane.YES_NO_OPTION);
        if (choice != JOptionPane.YES_OPTION) {
            return;
        }
        registry.removeCategory(removedUuid);
        String fallbackUuid = registry.getDefaultCategory().getId();
        if (onCategoryRemoved != null) {
            onCategoryRemoved.onRemoved(removedUuid, fallbackUuid);
        }
        reloadList(fallbackUuid);
    }

    private void importTaxonomy() {
        JFileChooser fc = new JFileChooser();
        if (fc.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        File f = fc.getSelectedFile();
        try {
            List<CategoryDefinition> merged = registry.importFromFile(f, true);
            reloadList(null);
            JOptionPane.showMessageDialog(this,
                    "Merged " + merged.size() + " new categories.",
                    "Import Complete", JOptionPane.INFORMATION_MESSAGE);
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(this,
                    "Failed to import taxonomy: " + ex.getMessage(),
                    "Import Error", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void exportTaxonomy() {
        JFileChooser fc = new JFileChooser();
        fc.setSelectedFile(new File("taxonomy.json"));
        if (fc.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        try {
            registry.exportToFile(fc.getSelectedFile());
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(this,
                    "Failed to export taxonomy: " + ex.getMessage(),
                    "Export Error", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void stopTableEditing() {
        if (i18nTable.isEditing() && i18nTable.getCellEditor() != null) {
            i18nTable.getCellEditor().stopCellEditing();
        }
    }

    private static class CategoryItem {
        final CategoryDefinition def;
        final String locale;

        CategoryItem(CategoryDefinition def, String locale) {
            this.def = def;
            this.locale = locale;
        }

        @Override
        public String toString() {
            String sc = def.getShortcutDigit() >= 0 ? ("[" + def.getShortcutDigit() + "] ") : "";
            return sc + def.resolveDisplayName(locale) + " (" + def.getStrokeHex() + ")";
        }
    }
}
