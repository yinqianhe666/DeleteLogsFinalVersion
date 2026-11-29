package com.yungotec;

import javax.swing.*;
import javax.swing.border.TitledBorder;
import javax.swing.table.DefaultTableModel;
import javax.swing.text.*;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.awt.event.InputMethodEvent;
import java.awt.event.InputMethodListener;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;

/**
 * 配置对话框
 * 用于配置FTP连接、删除目标和性能参数
 * 所有配置在一个页面展示
 */
public class ConfigDialog extends JDialog {
    
    // 编辑时重复检查的标志
    private boolean hasEditingDuplicate = false;
    
    // FTP连接配置组件
    private JTextField txtHost;
    private JSpinner spinPort;
    private JTextField txtUsername;
    private JTextField txtPassword;  // 密码不加密
    private JSpinner spinConnectTimeout;
    private JSpinner spinDataTimeout;
    private JSpinner spinRetryAttempts;
    private JSpinner spinRetryDelay;
    
    // 删除目标配置组件
    private JTable tableDirectories;
    private DefaultTableModel directoryModel;
    private JTable tableFiles;
    private DefaultTableModel fileModel;
    private JCheckBox chkSkipNonExistent;
    private JLabel lblDirCount;  // 目录数量标签
    private JLabel lblFileCount; // 文件数量标签
    
    // 按钮
    private JButton btnSave;
    private JButton btnCancel;
    private JButton btnRestoreDefaults;
    
    public ConfigDialog(JFrame parent) {
        super(parent, "FTP删除工具配置", true);
        initializeComponents();
        setupLayout();
        setupEventHandlers();
        loadConfigFromFile(); // 自动从文件加载配置
        
        // 设置对话框属性
        setSize(650, 620);  // 进一步减小宽度
        setResizable(false);
        setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
    }
    
    private void initializeComponents() {
        // FTP连接配置
        // 服务器地址 - 限制输入格式，只允许IP地址或域名字符
        txtHost = createServerAddressField();
        
        // 端口 - 数字输入，范围1-65535，特殊处理
        spinPort = createPortSpinner();
        spinPort.setPreferredSize(new Dimension(55, 20));
        
        // 用户名和密码
        txtUsername = new JTextField(9);
        txtUsername.setPreferredSize(new Dimension(80, 20));
        txtPassword = new JTextField(9);  // 使用普通文本框，不加密
        txtPassword.setPreferredSize(new Dimension(80, 20));
        
        // 超时设置 - 数字输入（秒）
        spinConnectTimeout = createNumberOnlySpinner(10, 1, 60, 1);
        spinConnectTimeout.setPreferredSize(new Dimension(55, 20));
        spinDataTimeout = createNumberOnlySpinner(30, 1, 120, 1);
        spinDataTimeout.setPreferredSize(new Dimension(55, 20));
        
        // 重试设置 - 数字输入
        spinRetryAttempts = createNumberOnlySpinner(3, 0, 10, 1);
        spinRetryAttempts.setPreferredSize(new Dimension(45, 20));
        spinRetryDelay = createNumberOnlySpinner(1, 0, 30, 1);  // 延迟也改为秒
        spinRetryDelay.setPreferredSize(new Dimension(55, 20));
        
        // 删除目标配置 - 添加"保留目录结构"列
        String[] dirColumns = {"目录路径", "保留目录结构"};
        directoryModel = new DefaultTableModel(dirColumns, 0) {
            @Override
            public Class<?> getColumnClass(int columnIndex) {
                if (columnIndex == 1) {
                    return Boolean.class;  // 第二列为复选框
                }
                return String.class;
            }
            
            @Override
            public boolean isCellEditable(int row, int column) {
                return true;  // 两列都可编辑
            }
        };
        tableDirectories = new JTable(directoryModel) {
            private String originalValue = "";
            
            @Override
            public boolean editCellAt(int row, int column, java.util.EventObject e) {
                // 重置重复标志
                hasEditingDuplicate = false;
                // 保存编辑前的原始值
                if (column == 0) {
                    originalValue = (String) getValueAt(row, column);
                }
                return super.editCellAt(row, column, e);
            }
            
            @Override
            public void editingStopped(javax.swing.event.ChangeEvent e) {
                int row = getEditingRow();
                int col = getEditingColumn();
                
                if (col == 0 && row >= 0) {  // 编辑的是路径列
                    String newValue = (String) getCellEditor().getCellEditorValue();
                    // 检查是否有重复
                    for (int i = 0; i < directoryModel.getRowCount(); i++) {
                        if (i != row && directoryModel.getValueAt(i, 0).equals(newValue)) {
                            hasEditingDuplicate = true;
                            super.editingStopped(e);  // 先结束编辑
                            JOptionPane.showMessageDialog(ConfigDialog.this, 
                                "目录路径 \"" + newValue + "\" 已存在！", 
                                "重复数据", 
                                JOptionPane.ERROR_MESSAGE);
                            // 恢复原值
                            directoryModel.setValueAt(originalValue, row, col);
                            return;
                        }
                    }
                }
                super.editingStopped(e);
            }
        };
        tableDirectories.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        tableDirectories.setFillsViewportHeight(true);
        tableDirectories.setRowHeight(18);  // 设置更紧凑的行高
        tableDirectories.getColumnModel().getColumn(0).setPreferredWidth(320);
        tableDirectories.getColumnModel().getColumn(1).setPreferredWidth(80);
        
        // 添加右键菜单 - 目录表格
        JPopupMenu dirPopupMenu = new JPopupMenu();
        JMenuItem dirDeleteItem = new JMenuItem("删除");
        dirDeleteItem.addActionListener(e -> {
            int[] rows = tableDirectories.getSelectedRows();
            if (rows.length > 0) {
                // 从后往前删除，避免索引错误
                for (int i = rows.length - 1; i >= 0; i--) {
                    directoryModel.removeRow(rows[i]);
                }
                updateCountLabels();
            }
        });
        dirPopupMenu.add(dirDeleteItem);
        
        // 添加鼠标监听器 - 目录表格
        tableDirectories.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                handleTablePopup(e, tableDirectories, dirPopupMenu);
            }
            
            @Override
            public void mouseReleased(MouseEvent e) {
                handleTablePopup(e, tableDirectories, dirPopupMenu);
            }
        });
        
        String[] fileColumns = {"文件路径"};
        fileModel = new DefaultTableModel(fileColumns, 0) {
            @Override
            public boolean isCellEditable(int row, int column) {
                return true;  // 允许编辑文件路径
            }
        };
        tableFiles = new JTable(fileModel) {
            private String originalValue = "";
            
            @Override
            public boolean editCellAt(int row, int column, java.util.EventObject e) {
                // 重置重复标志
                hasEditingDuplicate = false;
                // 保存编辑前的原始值
                if (column == 0) {
                    originalValue = (String) getValueAt(row, column);
                }
                return super.editCellAt(row, column, e);
            }
            
            @Override
            public void editingStopped(javax.swing.event.ChangeEvent e) {
                int row = getEditingRow();
                int col = getEditingColumn();
                
                if (col == 0 && row >= 0) {  // 编辑的是路径列
                    String newValue = (String) getCellEditor().getCellEditorValue();
                    // 检查是否有重复
                    for (int i = 0; i < fileModel.getRowCount(); i++) {
                        if (i != row && fileModel.getValueAt(i, 0).equals(newValue)) {
                            hasEditingDuplicate = true;
                            super.editingStopped(e);  // 先结束编辑
                            JOptionPane.showMessageDialog(ConfigDialog.this, 
                                "文件路径 \"" + newValue + "\" 已存在！", 
                                "重复数据", 
                                JOptionPane.ERROR_MESSAGE);
                            // 恢复原值
                            fileModel.setValueAt(originalValue, row, col);
                            return;
                        }
                    }
                }
                super.editingStopped(e);
            }
        };
        tableFiles.setFillsViewportHeight(true);
        tableFiles.setRowHeight(18);  // 设置更紧凑的行高
        tableFiles.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        
        // 添加右键菜单 - 文件表格
        JPopupMenu filePopupMenu = new JPopupMenu();
        JMenuItem fileDeleteItem = new JMenuItem("删除");
        fileDeleteItem.addActionListener(e -> {
            int[] rows = tableFiles.getSelectedRows();
            if (rows.length > 0) {
                // 从后往前删除，避免索引错误
                for (int i = rows.length - 1; i >= 0; i--) {
                    fileModel.removeRow(rows[i]);
                }
                updateCountLabels();
            }
        });
        filePopupMenu.add(fileDeleteItem);
        
        // 添加鼠标监听器 - 文件表格
        tableFiles.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                handleTablePopup(e, tableFiles, filePopupMenu);
            }
            
            @Override
            public void mouseReleased(MouseEvent e) {
                handleTablePopup(e, tableFiles, filePopupMenu);
            }
        });
        
        chkSkipNonExistent = new JCheckBox("跳过不存在的目录和文件");
        
        // 按钮
        btnRestoreDefaults = new JButton("恢复默认");
        btnSave = new JButton("保存配置");
        btnCancel = new JButton("取消");
    }
    
    private void setupLayout() {
        setLayout(new BorderLayout());
        
        // 创建主面板
        JPanel mainPanel = new JPanel();
        mainPanel.setLayout(new BoxLayout(mainPanel, BoxLayout.Y_AXIS));
        mainPanel.setBorder(BorderFactory.createEmptyBorder(5, 5, 5, 5));
        
        // 1. FTP连接配置部分
        JPanel ftpPanel = createFtpPanel();
        mainPanel.add(ftpPanel);
        mainPanel.add(Box.createVerticalStrut(5));
        
        // 2. 删除目标配置部分
        JPanel targetPanel = createTargetPanel();
        mainPanel.add(targetPanel);
        
        // 将主面板放入滚动面板
        JScrollPane scrollPane = new JScrollPane(mainPanel);
        scrollPane.setVerticalScrollBarPolicy(JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED);
        scrollPane.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scrollPane.getVerticalScrollBar().setUnitIncrement(16);
        
        // 按钮面板 - 恢复默认在左，保存和取消在右
        JPanel buttonPanel = new JPanel(new BorderLayout());
        buttonPanel.setBorder(BorderFactory.createEmptyBorder(3, 5, 5, 5));
        
        JPanel leftButtonPanel = new JPanel(new FlowLayout(FlowLayout.LEFT));
        leftButtonPanel.add(btnRestoreDefaults);
        
        JPanel rightButtonPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        rightButtonPanel.add(btnSave);
        rightButtonPanel.add(Box.createHorizontalStrut(10));
        rightButtonPanel.add(btnCancel);
        
        buttonPanel.add(leftButtonPanel, BorderLayout.WEST);
        buttonPanel.add(rightButtonPanel, BorderLayout.EAST);
        
        add(scrollPane, BorderLayout.CENTER);
        add(buttonPanel, BorderLayout.SOUTH);
    }
    
    private JPanel createFtpPanel() {
        JPanel panel = new JPanel(new BorderLayout());
        panel.setBorder(new TitledBorder("FTP连接配置"));
        panel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 130));
        
        JPanel contentPanel = new JPanel(new GridBagLayout());
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.insets = new Insets(2, 3, 2, 3);
        gbc.anchor = GridBagConstraints.WEST;
        gbc.fill = GridBagConstraints.HORIZONTAL; // 设置水平填充
        
        // 第一行：服务器和端口
        gbc.gridx = 0; gbc.gridy = 0;
        gbc.weightx = 0.0;
        contentPanel.add(new JLabel("服务器地址:"), gbc);
        gbc.gridx = 1;
        gbc.weightx = 1.0;
        contentPanel.add(txtHost, gbc);
        
        gbc.gridx = 2;
        gbc.weightx = 0.0;
        contentPanel.add(new JLabel("端口:"), gbc);
        gbc.gridx = 3;
        gbc.weightx = 0.5;
        contentPanel.add(spinPort, gbc);
        
        // 第二行：用户名和密码
        gbc.gridx = 0; gbc.gridy = 1;
        gbc.weightx = 0.0;
        contentPanel.add(new JLabel("用户名:"), gbc);
        gbc.gridx = 1;
        gbc.weightx = 1.0;
        contentPanel.add(txtUsername, gbc);
        
        gbc.gridx = 2;
        gbc.weightx = 0.0;
        contentPanel.add(new JLabel("密码:"), gbc);
        gbc.gridx = 3;
        gbc.weightx = 1.0;
        contentPanel.add(txtPassword, gbc);
        
        // 第三行： 连接超时和数据超时
        gbc.gridx = 0; gbc.gridy = 2;
        gbc.weightx = 0.0;
        contentPanel.add(new JLabel("连接超时(秒):"), gbc);
        gbc.gridx = 1;
        gbc.weightx = 1.0;
        contentPanel.add(spinConnectTimeout, gbc);
        
        gbc.gridx = 2;
        gbc.weightx = 0.0;
        contentPanel.add(new JLabel("数据超时(秒):"), gbc);
        gbc.gridx = 3;
        gbc.weightx = 1.0;
        contentPanel.add(spinDataTimeout, gbc);
        
        // 第四行：重试次数和延迟
        gbc.gridx = 0; gbc.gridy = 3;
        gbc.weightx = 0.0;
        contentPanel.add(new JLabel("重试次数:"), gbc);
        gbc.gridx = 1;
        gbc.weightx = 1.0;
        contentPanel.add(spinRetryAttempts, gbc);
        
        gbc.gridx = 2;
        gbc.weightx = 0.0;
        contentPanel.add(new JLabel("重试延迟(秒):"), gbc);
        gbc.gridx = 3;
        gbc.weightx = 1.0;
        contentPanel.add(spinRetryDelay, gbc);
        
        panel.add(contentPanel, BorderLayout.CENTER);
        return panel;
    }
    
    private JPanel createTargetPanel() {
        JPanel panel = new JPanel(new BorderLayout());
        panel.setBorder(new TitledBorder("删除目标配置"));
        panel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 400));
        
        JPanel contentPanel = new JPanel(new GridBagLayout());
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.insets = new Insets(2, 2, 2, 2);
        gbc.fill = GridBagConstraints.BOTH;
        
        // 完全清空的目录区域
        lblDirCount = new JLabel("完全清空的目录: (0)");
        gbc.gridx = 0; gbc.gridy = 0;
        gbc.gridwidth = 2;
        gbc.weightx = 1.0;
        gbc.weighty = 0.0;
        contentPanel.add(lblDirCount, gbc);
        
        // 目录表格
        JScrollPane scrollDirs = new JScrollPane(tableDirectories);
        scrollDirs.setPreferredSize(new Dimension(420, 145));  // 进一步减小宽度
        gbc.gridx = 0; gbc.gridy = 1;
        gbc.gridwidth = 1;
        gbc.weightx = 1.0;
        gbc.weighty = 0.5;
        contentPanel.add(scrollDirs, gbc);
        
        // 目录操作按钮（放在右侧）
        JPanel dirButtonPanel = new JPanel();
        dirButtonPanel.setLayout(new BoxLayout(dirButtonPanel, BoxLayout.Y_AXIS));
        JButton btnAddDir = new JButton("增加");
        JButton btnDelDir = new JButton("删除");
        JButton btnClearDir = new JButton("清空");
        dirButtonPanel.add(btnAddDir);
        dirButtonPanel.add(Box.createVerticalStrut(5));
        dirButtonPanel.add(btnDelDir);
        dirButtonPanel.add(Box.createVerticalStrut(5));
        dirButtonPanel.add(btnClearDir);
        gbc.gridx = 1; gbc.gridy = 1;
        gbc.gridwidth = 1;
        gbc.weightx = 0.0;
        contentPanel.add(dirButtonPanel, gbc);
        
        // 单个文件删除区域
        lblFileCount = new JLabel("单个文件删除: (0)");
        gbc.gridx = 0; gbc.gridy = 2;
        gbc.gridwidth = 2;
        gbc.weightx = 1.0;
        gbc.weighty = 0.0;
        contentPanel.add(lblFileCount, gbc);
        
        // 文件表格
        JScrollPane scrollFiles = new JScrollPane(tableFiles);
        scrollFiles.setPreferredSize(new Dimension(420, 145));  // 进一步减小宽度
        gbc.gridx = 0; gbc.gridy = 3;
        gbc.gridwidth = 1;
        gbc.weightx = 1.0;
        gbc.weighty = 0.3;
        contentPanel.add(scrollFiles, gbc);
        
        // 文件操作按钮（放在右侧）
        JPanel fileButtonPanel = new JPanel();
        fileButtonPanel.setLayout(new BoxLayout(fileButtonPanel, BoxLayout.Y_AXIS));
        JButton btnAddFile = new JButton("增加");
        JButton btnDelFile = new JButton("删除");
        JButton btnClearFile = new JButton("清空");
        fileButtonPanel.add(btnAddFile);
        fileButtonPanel.add(Box.createVerticalStrut(5));
        fileButtonPanel.add(btnDelFile);
        fileButtonPanel.add(Box.createVerticalStrut(5));
        fileButtonPanel.add(btnClearFile);
        gbc.gridx = 1; gbc.gridy = 3;
        gbc.gridwidth = 1;
        gbc.weightx = 0.0;
        contentPanel.add(fileButtonPanel, gbc);
        
        // 删除选项
        JPanel optionPanel = new JPanel(new FlowLayout(FlowLayout.LEFT));
        optionPanel.add(chkSkipNonExistent);
        
        gbc.gridx = 0; gbc.gridy = 4;
        gbc.gridwidth = 2;
        gbc.weighty = 0.0;
        contentPanel.add(optionPanel, gbc);
        
        // 添加按钮事件
        btnAddDir.addActionListener(e -> {
            String dir = JOptionPane.showInputDialog(this, "输入目录路径(必须以/开头):", "/app/");
            if (dir != null) {
                dir = dir.trim();
                // 验证是否为空
                if (dir.isEmpty()) {
                    JOptionPane.showMessageDialog(this, 
                        "目录路径不能为空！", 
                        "输入错误", 
                        JOptionPane.ERROR_MESSAGE);
                    return;
                }
                // 验证目录路径是否以/开头
                if (!dir.startsWith("/")) {
                    JOptionPane.showMessageDialog(this, 
                        "目录路径必须以 / 开头！", 
                        "输入错误", 
                        JOptionPane.ERROR_MESSAGE);
                    return;
                }
                // 检查是否已存在相同的目录
                for (int i = 0; i < directoryModel.getRowCount(); i++) {
                    String existingPath = (String) directoryModel.getValueAt(i, 0);
                    if (existingPath.equals(dir)) {
                        JOptionPane.showMessageDialog(this, 
                            "该目录路径已存在！", 
                            "重复数据", 
                            JOptionPane.WARNING_MESSAGE);
                        return;
                    }
                }
                // 添加目录，默认保留目录结构为true
                directoryModel.addRow(new Object[]{dir, Boolean.TRUE});
                updateCountLabels();  // 更新数量
            }
        });
        
        btnDelDir.addActionListener(e -> {
            int[] rows = tableDirectories.getSelectedRows();
            if (rows.length > 0) {
                // 从后往前删除，避免索引错误
                for (int i = rows.length - 1; i >= 0; i--) {
                    directoryModel.removeRow(rows[i]);
                }
                updateCountLabels();  // 更新数量
            }
        });
        
        btnClearDir.addActionListener(e -> {
            directoryModel.setRowCount(0);
            updateCountLabels();  // 更新数量
        });
        
        btnAddFile.addActionListener(e -> {
            String file = JOptionPane.showInputDialog(this, "输入文件完整路径(必须以/开头):", "/app/data/");
            if (file != null) {
                file = file.trim();
                // 验证是否为空
                if (file.isEmpty()) {
                    JOptionPane.showMessageDialog(this, 
                        "文件路径不能为空！", 
                        "输入错误", 
                        JOptionPane.ERROR_MESSAGE);
                    return;
                }
                // 验证文件路径是否以/开头
                if (!file.startsWith("/")) {
                    JOptionPane.showMessageDialog(this, 
                        "文件路径必须以 / 开头！", 
                        "输入错误", 
                        JOptionPane.ERROR_MESSAGE);
                    return;
                }
                // 检查是否已存在相同的文件
                for (int i = 0; i < fileModel.getRowCount(); i++) {
                    String existingFile = (String) fileModel.getValueAt(i, 0);
                    if (existingFile.equals(file)) {
                        JOptionPane.showMessageDialog(this, 
                            "该文件路径已存在！", 
                            "重复数据", 
                            JOptionPane.WARNING_MESSAGE);
                        return;
                    }
                }
                fileModel.addRow(new Object[]{file});
                updateCountLabels();  // 更新数量
            }
        });
        
        btnDelFile.addActionListener(e -> {
            int[] rows = tableFiles.getSelectedRows();
            if (rows.length > 0) {
                // 从后往前删除，避免索引错误
                for (int i = rows.length - 1; i >= 0; i--) {
                    fileModel.removeRow(rows[i]);
                }
                updateCountLabels();  // 更新数量
            }
        });
        
        btnClearFile.addActionListener(e -> {
            fileModel.setRowCount(0);
            updateCountLabels();  // 更新数量
        });
        
        panel.add(contentPanel, BorderLayout.CENTER);
        return panel;
    }
    
    /**
     * 加载默认配置
     */
    private void loadDefaultConfig() {
        // 先停止表格的编辑状态
        if (tableDirectories.isEditing()) {
            tableDirectories.getCellEditor().cancelCellEditing();
        }
        if (tableFiles.isEditing()) {
            tableFiles.getCellEditor().cancelCellEditing();
        }
        
        // FTP连接默认配置
        txtHost.setText("192.168.64.240");
        spinPort.setValue(6001);
        txtUsername.setText("REDACTED_FTP_USERNAME");
        txtPassword.setText("REDACTED_FTP_PASSWORD");
        spinConnectTimeout.setValue(10);
        spinDataTimeout.setValue(30);
        spinRetryAttempts.setValue(3);
        spinRetryDelay.setValue(1);
        
        // 清空现有表格
        directoryModel.setRowCount(0);
        fileModel.setRowCount(0);
        
        // 默认目录列表
        directoryModel.addRow(new Object[]{"/app/compact", Boolean.TRUE});
        directoryModel.addRow(new Object[]{"/app/COMTRADE", Boolean.TRUE});
        directoryModel.addRow(new Object[]{"/app/COMTRADE_CN", Boolean.TRUE});
        directoryModel.addRow(new Object[]{"/app/COMTRADE_FHZ", Boolean.TRUE});
        directoryModel.addRow(new Object[]{"/app/HISTORY", Boolean.TRUE});
        directoryModel.addRow(new Object[]{"/app/data/data", Boolean.TRUE});
        
        // 默认文件列表
        fileModel.addRow(new Object[]{"/app/data/log_err.txt"});
        fileModel.addRow(new Object[]{"/app/data/log_lnk_event.txt"});
        fileModel.addRow(new Object[]{"/app/data/log_printf.txt"});
        fileModel.addRow(new Object[]{"/app/data/log_soe.txt"});
        fileModel.addRow(new Object[]{"/app/data/log_yx.txt"});
        fileModel.addRow(new Object[]{"/app/data/log_operate.txt"});
        
        chkSkipNonExistent.setSelected(true);
        
        // 更新数量显示
        updateCountLabels();
        
        JOptionPane.showMessageDialog(this, 
            "已恢复到默认配置", 
            "提示", 
            JOptionPane.INFORMATION_MESSAGE);
    }
    
    private void setupEventHandlers() {
        btnRestoreDefaults.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                int result = JOptionPane.showConfirmDialog(
                    ConfigDialog.this,
                    "确定要恢复到默认配置吗？\n当前的配置将会被覆盖。",
                    "确认恢复默认",
                    JOptionPane.YES_NO_OPTION,
                    JOptionPane.QUESTION_MESSAGE
                );
                
                if (result == JOptionPane.YES_OPTION) {
                    loadDefaultConfig();
                }
            }
        });
        
        btnSave.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                saveConfig();
            }
        });
        
        btnCancel.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                dispose();
            }
        });
    }
    
    
    /**
     * 检查表格中是否有重复数据
     */
    private boolean checkForDuplicates() {
        // 检查目录重复
        for (int i = 0; i < directoryModel.getRowCount(); i++) {
            String path = (String) directoryModel.getValueAt(i, 0);
            if (path == null || path.trim().isEmpty()) {
                JOptionPane.showMessageDialog(this, 
                    "目录路径不能为空！", 
                    "数据错误", 
                    JOptionPane.ERROR_MESSAGE);
                return true; // 有错误
            }
            for (int j = i + 1; j < directoryModel.getRowCount(); j++) {
                if (path.equals(directoryModel.getValueAt(j, 0))) {
                    JOptionPane.showMessageDialog(this, 
                        "目录列表中存在重复路径：\n" + path, 
                        "重复数据", 
                        JOptionPane.ERROR_MESSAGE);
                    return true; // 有重复
                }
            }
        }
        
        // 检查文件重复
        for (int i = 0; i < fileModel.getRowCount(); i++) {
            String path = (String) fileModel.getValueAt(i, 0);
            if (path == null || path.trim().isEmpty()) {
                JOptionPane.showMessageDialog(this, 
                    "文件路径不能为空！", 
                    "数据错误", 
                    JOptionPane.ERROR_MESSAGE);
                return true; // 有错误
            }
            for (int j = i + 1; j < fileModel.getRowCount(); j++) {
                if (path.equals(fileModel.getValueAt(j, 0))) {
                    JOptionPane.showMessageDialog(this, 
                        "文件列表中存在重复路径：\n" + path, 
                        "重复数据", 
                        JOptionPane.ERROR_MESSAGE);
                    return true; // 有重复
                }
            }
        }
        
        return false; // 无重复
    }
    
    /**
     * 保存配置到JSON文件
     */
    private void saveConfig() {
        // 重置重复标志
        hasEditingDuplicate = false;
        
        // 先停止表格的编辑状态，确保编辑的值被提交
        if (tableDirectories.isEditing()) {
            tableDirectories.getCellEditor().stopCellEditing();
        }
        
        if (tableFiles.isEditing()) {
            tableFiles.getCellEditor().stopCellEditing();
        }
        
        // 如果编辑中发现重复，则不保存
        if (hasEditingDuplicate) {
            hasEditingDuplicate = false; // 重置标志
            return; // 已经显示过错误提示了，直接返回
        }
        
        // 再次全面检查是否有重复数据
        if (checkForDuplicates()) {
            return; // 有重复或错误，不保存
        }
        
        try {
            ObjectMapper mapper = new ObjectMapper();
            ObjectNode rootNode = mapper.createObjectNode();
            
            // 保存FTP连接配置
            ObjectNode ftpNode = mapper.createObjectNode();
            ftpNode.put("host", txtHost.getText().trim());
            ftpNode.put("port", (Integer) spinPort.getValue());
            ftpNode.put("username", txtUsername.getText().trim());
            ftpNode.put("password", txtPassword.getText()); // 明文保存密码
            ftpNode.put("connectTimeout", (Integer) spinConnectTimeout.getValue());
            ftpNode.put("dataTimeout", (Integer) spinDataTimeout.getValue());
            ftpNode.put("retryAttempts", (Integer) spinRetryAttempts.getValue());
            ftpNode.put("retryDelay", (Integer) spinRetryDelay.getValue());
            rootNode.set("ftpConnection", ftpNode);
            
            // 保存删除目标配置
            ObjectNode targetsNode = mapper.createObjectNode();
            
            // 保存目录列表
            ArrayNode dirsArray = mapper.createArrayNode();
            for (int i = 0; i < directoryModel.getRowCount(); i++) {
                ObjectNode dirNode = mapper.createObjectNode();
                dirNode.put("path", (String) directoryModel.getValueAt(i, 0));
                dirNode.put("keepStructure", (Boolean) directoryModel.getValueAt(i, 1));
                dirsArray.add(dirNode);
            }
            targetsNode.set("clearDirectories", dirsArray);
            
            // 保存文件列表
            ArrayNode filesArray = mapper.createArrayNode();
            for (int i = 0; i < fileModel.getRowCount(); i++) {
                filesArray.add((String) fileModel.getValueAt(i, 0));
            }
            targetsNode.set("deleteFiles", filesArray);
            
            // 保存选项
            targetsNode.put("skipNonExistent", chkSkipNonExistent.isSelected());
            rootNode.set("deletionTargets", targetsNode);
            
            // 确保目录存在
            File configDir = new File("config");
            if (!configDir.exists()) {
                configDir.mkdirs();
            }
            
            // 写入文件（格式化输出）
            mapper.writerWithDefaultPrettyPrinter().writeValue(new File("config/app-config.json"), rootNode);
            
            JOptionPane.showMessageDialog(this, 
                "配置已成功保存到: config/app-config.json",
                "保存成功",
                JOptionPane.INFORMATION_MESSAGE);
            dispose();
            
        } catch (IOException e) {
            JOptionPane.showMessageDialog(this, 
                "保存配置文件失败: " + e.getMessage(),
                "错误",
                JOptionPane.ERROR_MESSAGE);
        }
    }
    
    /**
     * 更新目录和文件数量显示
     */
    private void updateCountLabels() {
        if (lblDirCount != null) {
            lblDirCount.setText("完全清空的目录: (" + directoryModel.getRowCount() + ")");
        }
        if (lblFileCount != null) {
            lblFileCount.setText("单个文件删除: (" + fileModel.getRowCount() + ")");
        }
    }
    
    /**
     * 处理表格右键菜单
     */
    private void handleTablePopup(MouseEvent e, JTable table, JPopupMenu popupMenu) {
        if (e.isPopupTrigger()) {
            int row = table.rowAtPoint(e.getPoint());
            int[] selectedRows = table.getSelectedRows();
            
            // 如果点击的行不在选中的行中，则选择该行
            boolean isRowSelected = false;
            for (int selectedRow : selectedRows) {
                if (selectedRow == row) {
                    isRowSelected = true;
                    break;
                }
            }
            
            if (!isRowSelected && row >= 0) {
                table.setRowSelectionInterval(row, row);
            }
            
            // 只有选中了行才显示菜单
            if (table.getSelectedRowCount() > 0) {
                popupMenu.show(table, e.getX(), e.getY());
            }
        }
    }
    
    
    /**
     * 从文件加载配置
     */
    private void loadConfigFromFile() {
        File configFile = new File("config/app-config.json");
        if (!configFile.exists()) {
            // 如果配置文件不存在，显示空配置让用户自行填写
            // 设置合理的默认值
            txtHost.setText("");
            spinPort.setValue(6001);  // 常用的FTP端口
            txtUsername.setText("");
            txtPassword.setText("");
            spinConnectTimeout.setValue(10);
            spinDataTimeout.setValue(30);
            spinRetryAttempts.setValue(3);
            spinRetryDelay.setValue(1);
            
            // 清空表格
            directoryModel.setRowCount(0);
            fileModel.setRowCount(0);
            
            chkSkipNonExistent.setSelected(true);
            updateCountLabels();
            
            // 提示用户
            JOptionPane.showMessageDialog(this, 
                "配置文件不存在，请填写配置信息并保存。", 
                "提示", 
                JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        
        try {
            // 使用Jackson读取JSON文件
            ObjectMapper mapper = new ObjectMapper();
            JsonNode rootNode = mapper.readTree(configFile);
            
            // 加载FTP连接配置
            JsonNode ftpNode = rootNode.path("ftpConnection");
            if (!ftpNode.isMissingNode()) {
                txtHost.setText(ftpNode.path("host").asText("192.168.64.240"));
                spinPort.setValue(ftpNode.path("port").asInt(6001));
                txtUsername.setText(ftpNode.path("username").asText("REDACTED_FTP_USERNAME"));
                txtPassword.setText(ftpNode.path("password").asText(""));
                spinConnectTimeout.setValue(ftpNode.path("connectTimeout").asInt(10));
                spinDataTimeout.setValue(ftpNode.path("dataTimeout").asInt(30));
                spinRetryAttempts.setValue(ftpNode.path("retryAttempts").asInt(3));
                spinRetryDelay.setValue(ftpNode.path("retryDelay").asInt(1));
            }
            
            // 加载删除目标配置
            JsonNode targetsNode = rootNode.path("deletionTargets");
            if (!targetsNode.isMissingNode()) {
                // 清空现有数据
                directoryModel.setRowCount(0);
                fileModel.setRowCount(0);
                
                // 加载目录列表
                JsonNode dirsArray = targetsNode.path("clearDirectories");
                if (dirsArray.isArray()) {
                    for (JsonNode dirNode : dirsArray) {
                        String path = dirNode.path("path").asText();
                        boolean keepStructure = dirNode.path("keepStructure").asBoolean(true);
                        if (!path.isEmpty()) {
                            directoryModel.addRow(new Object[]{path, keepStructure});
                        }
                    }
                }
                
                // 加载文件列表
                JsonNode filesArray = targetsNode.path("deleteFiles");
                if (filesArray.isArray()) {
                    for (JsonNode fileNode : filesArray) {
                        String filePath = fileNode.asText();
                        if (!filePath.isEmpty()) {
                            fileModel.addRow(new Object[]{filePath});
                        }
                    }
                }
                
                // 加载选项
                chkSkipNonExistent.setSelected(targetsNode.path("skipNonExistent").asBoolean(true));
            }
            
            // 更新数量显示
            updateCountLabels();
            
        } catch (IOException e) {
            // 读取失败时显示错误
            JOptionPane.showMessageDialog(this, 
                "读取配置文件失败: " + e.getMessage(), 
                "错误", 
                JOptionPane.ERROR_MESSAGE);
        }
    }
    
    /**
     * 创建只允许输入数字的Spinner
     */
    private JSpinner createNumberOnlySpinner(int value, int min, int max, int step) {
        SpinnerNumberModel model = new SpinnerNumberModel(value, min, max, step);
        JSpinner spinner = new JSpinner(model);
        
        // 获取文本编辑器
        JSpinner.NumberEditor editor = new JSpinner.NumberEditor(spinner, "#");
        spinner.setEditor(editor);
        JFormattedTextField textField = editor.getTextField();
        
        // 设置文本左对齐（数字显示在左边）
        textField.setHorizontalAlignment(JTextField.LEFT);
        
        // 计算最大位数
        final int maxDigits = String.valueOf(max).length();
        
        // 创建只允许数字的文档过滤器，并自动限制范围
        ((AbstractDocument) textField.getDocument()).setDocumentFilter(new DocumentFilter() {
            @Override
            public void insertString(FilterBypass fb, int offset, String string, AttributeSet attr)
                    throws BadLocationException {
                // 检查每个字符是否为数字
                if (string != null) {
                    for (char c : string.toCharArray()) {
                        if (!Character.isDigit(c)) {
                            return; // 拒绝非数字，保持原文本
                        }
                    }
                }
                
                String currentText = fb.getDocument().getText(0, fb.getDocument().getLength());
                String newText = currentText.substring(0, offset) + string + currentText.substring(offset);
                
                // 移除前导零
                newText = newText.replaceFirst("^0+(?!$)", "");
                
                // 限制位数
                if (newText.length() > maxDigits) {
                    return;
                }
                
                try {
                    int newValue = Integer.parseInt(newText);
                    if (newValue > max) {
                        // 如果超过最大值，立即设为最大值
                        fb.replace(0, fb.getDocument().getLength(), String.valueOf(max), attr);
                        spinner.setValue(max);
                    } else if (newValue < min && !newText.isEmpty()) {
                        // 如果小于最小值，保持原值
                        return;
                    } else {
                        super.insertString(fb, offset, string, attr);
                        spinner.setValue(newValue);
                    }
                } catch (NumberFormatException e) {
                    // 忽略无效输入
                }
            }
            
            @Override
            public void replace(FilterBypass fb, int offset, int length, String text, AttributeSet attrs)
                    throws BadLocationException {
                // 允许删除操作
                if (text == null || text.isEmpty()) {
                    super.replace(fb, offset, length, text, attrs);
                    // 更新spinner值
                    try {
                        String currentText = fb.getDocument().getText(0, fb.getDocument().getLength());
                        if (!currentText.isEmpty()) {
                            int val = Integer.parseInt(currentText);
                            spinner.setValue(Math.max(min, Math.min(max, val)));
                        }
                    } catch (Exception e) {
                        // 忽略
                    }
                    return;
                }
                
                // 检查每个字符是否为数字
                for (char c : text.toCharArray()) {
                    if (!Character.isDigit(c)) {
                        return; // 拒绝非数字，保持原文本
                    }
                }
                
                String currentText = fb.getDocument().getText(0, fb.getDocument().getLength());
                String newText = currentText.substring(0, offset) + text + currentText.substring(offset + length);
                
                // 移除前导零
                newText = newText.replaceFirst("^0+(?!$)", "");
                
                // 限制位数
                if (newText.length() > maxDigits) {
                    return;
                }
                
                try {
                    int newValue = Integer.parseInt(newText);
                    if (newValue > max) {
                        // 如果超过最大值，立即设为最大值
                        fb.replace(0, fb.getDocument().getLength(), String.valueOf(max), attrs);
                        spinner.setValue(max);
                    } else if (newValue < min && !newText.isEmpty()) {
                        // 如果小于最小值，保持原值
                        return;
                    } else {
                        super.replace(fb, offset, length, text, attrs);
                        spinner.setValue(newValue);
                    }
                } catch (NumberFormatException e) {
                    // 忽略无效输入
                }
            }
        });
        
        // 添加键盘监听器，阻止非数字键
        textField.addKeyListener(new KeyAdapter() {
            @Override
            public void keyTyped(KeyEvent e) {
                char c = e.getKeyChar();
                // 只允许数字和控制字符
                if (!Character.isDigit(c) && !Character.isISOControl(c)) {
                    e.consume(); // 完全阻止非数字字符
                }
            }
        });
        
        // 添加输入法监听器，阻止中文输入法输入
        textField.addInputMethodListener(new InputMethodListener() {
            @Override
            public void inputMethodTextChanged(InputMethodEvent event) {
                // 阻止所有输入法文本
                event.consume();
            }
            
            @Override
            public void caretPositionChanged(InputMethodEvent event) {
                // 不需要处理
            }
        });
        
        // 添加焦点监听器，确保值在范围内
        textField.addFocusListener(new java.awt.event.FocusAdapter() {
            @Override
            public void focusLost(java.awt.event.FocusEvent e) {
                try {
                    String text = textField.getText();
                    if (text.isEmpty()) {
                        textField.setText(String.valueOf(min));
                        spinner.setValue(min);
                    } else {
                        int val = Integer.parseInt(text);
                        if (val > max) {
                            textField.setText(String.valueOf(max));
                            spinner.setValue(max);
                        } else if (val < min) {
                            textField.setText(String.valueOf(min));
                            spinner.setValue(min);
                        } else {
                            spinner.setValue(val);
                        }
                    }
                } catch (NumberFormatException ex) {
                    textField.setText(String.valueOf(value));
                    spinner.setValue(value);
                }
            }
            
            @Override
            public void focusGained(java.awt.event.FocusEvent e) {
                // 获得焦点时，将光标设置到末尾
                SwingUtilities.invokeLater(() -> {
                    textField.setCaretPosition(textField.getText().length());
                });
            }
        });
        
        return spinner;
    }
    
    /**
     * 创建端口输入框 - 特殊处理
     * 1. 最多5位数字
     * 2. 输入超过65535立即变为65535
     * 3. 完全阻止中英文输入
     * 4. 不显示千分位逗号
     */
    private JSpinner createPortSpinner() {
        // 创建简单的JTextField
        JTextField portField = new JTextField("6001");
        portField.setHorizontalAlignment(JTextField.LEFT);  // 左对齐，数字显示在左边
        
        // 创建Spinner并使用JTextField作为编辑器
        SpinnerNumberModel model = new SpinnerNumberModel(6001, 1, 65535, 1);
        JSpinner spinner = new JSpinner(model);
        spinner.setEditor(new JPanel(new BorderLayout()) {{
            add(portField, BorderLayout.CENTER);
        }});
        
        // 创建文档过滤器
        ((AbstractDocument) portField.getDocument()).setDocumentFilter(new DocumentFilter() {
            @Override
            public void insertString(FilterBypass fb, int offset, String string, AttributeSet attr) 
                    throws BadLocationException {
                handleInput(fb, offset, string, 0, attr);
            }
            
            @Override
            public void replace(FilterBypass fb, int offset, int length, String text, AttributeSet attrs) 
                    throws BadLocationException {
                handleInput(fb, offset, text, length, attrs);
            }
            
            private void handleInput(FilterBypass fb, int offset, String input, int length, AttributeSet attrs)
                    throws BadLocationException {
                // 允许删除操作
                if (input == null || input.isEmpty()) {
                    fb.replace(offset, length, "", attrs);
                    updateSpinnerValue(fb);
                    return;
                }
                
                // 严格检查：只允许纯数字
                for (char c : input.toCharArray()) {
                    if (!Character.isDigit(c)) {
                        return; // 拒绝所有非数字字符，保持原文本不变
                    }
                }
                
                // 计算新值
                String currentText = fb.getDocument().getText(0, fb.getDocument().getLength());
                String newText = currentText.substring(0, offset) + input + currentText.substring(offset + length);
                
                // 移除前导零（除非只有0）
                newText = newText.replaceFirst("^0+(?!$)", "");
                
                // 限制5位数
                if (newText.length() > 5) {
                    return; // 拒绝输入，保持原文本
                }
                
                // 检查值范围
                try {
                    int value = Integer.parseInt(newText);
                    if (value > 65535) {
                        // 立即替换为65535
                        fb.replace(0, fb.getDocument().getLength(), "65535", attrs);
                        spinner.setValue(65535);
                    } else if (value >= 1) {
                        // 正常输入
                        fb.replace(offset, length, input, attrs);
                        spinner.setValue(value);
                    } else if (value == 0 && newText.equals("0")) {
                        // 允许输入单个0，但设置为最小值1
                        fb.replace(offset, length, input, attrs);
                        spinner.setValue(1);
                    }
                } catch (NumberFormatException e) {
                    // 如果解析失败，拒绝输入，保持原文本
                    return;
                }
            }
            
            private void updateSpinnerValue(FilterBypass fb) {
                try {
                    String text = fb.getDocument().getText(0, fb.getDocument().getLength());
                    if (!text.isEmpty()) {
                        int value = Integer.parseInt(text);
                        spinner.setValue(Math.max(1, Math.min(65535, value)));
                    }
                } catch (Exception e) {
                    // 忽略
                }
            }
            
            @Override
            public void remove(FilterBypass fb, int offset, int length) throws BadLocationException {
                super.remove(fb, offset, length);
                updateSpinnerValue(fb);
            }
        });
        
        // 键盘监听器，额外的保护
        portField.addKeyListener(new KeyAdapter() {
            @Override
            public void keyTyped(KeyEvent e) {
                char c = e.getKeyChar();
                
                // 只允许数字和控制字符
                if (!Character.isDigit(c) && !Character.isISOControl(c)) {
                    e.consume();
                    return;
                }
                
                // 检查长度限制
                if (Character.isDigit(c) && portField.getText().length() >= 5) {
                    e.consume();
                }
            }
        });
        
        // 焦点监听器，失去焦点时验证，获得焦点时光标移到末尾
        portField.addFocusListener(new java.awt.event.FocusAdapter() {
            @Override
            public void focusLost(java.awt.event.FocusEvent e) {
                try {
                    String text = portField.getText();
                    if (text.isEmpty()) {
                        portField.setText("1");
                        spinner.setValue(1);
                    } else {
                        int value = Integer.parseInt(text);
                        if (value > 65535) {
                            portField.setText("65535");
                            spinner.setValue(65535);
                        } else if (value < 1) {
                            portField.setText("1");
                            spinner.setValue(1);
                        } else {
                            spinner.setValue(value);
                        }
                    }
                } catch (NumberFormatException ex) {
                    portField.setText("6001");
                    spinner.setValue(6001);
                }
            }
            
            @Override
            public void focusGained(java.awt.event.FocusEvent e) {
                // 获得焦点时，将光标设置到末尾
                SwingUtilities.invokeLater(() -> {
                    portField.setCaretPosition(portField.getText().length());
                });
            }
        });
        
        // 添加输入法监听器，阻止中文输入法输入
        portField.addInputMethodListener(new InputMethodListener() {
            @Override
            public void inputMethodTextChanged(InputMethodEvent event) {
                // 阻止所有输入法文本
                event.consume();
            }
            
            @Override
            public void caretPositionChanged(InputMethodEvent event) {
                // 不需要处理
            }
        });
        
        // 监听spinner模型的变化，同步更新TextField
        spinner.addChangeListener(e -> {
            Object value = spinner.getValue();
            if (value != null) {
                portField.setText(value.toString());
            }
        });
        
        return spinner;
    }
    
    /**
     * 创建只允许输入IP地址格式的文本框
     * 严格限制IP地址输入格式：xxx.xxx.xxx.xxx
     */
    private JTextField createServerAddressField() {
        JTextField field = new JTextField(12);
        field.setPreferredSize(new Dimension(100, 20));
        field.setToolTipText("输入服务器IP地址（格式：xxx.xxx.xxx.xxx）");
        
        // 添加文档过滤器，严格控制IP地址格式
        ((AbstractDocument) field.getDocument()).setDocumentFilter(new DocumentFilter() {
            @Override
            public void insertString(FilterBypass fb, int offset, String string, AttributeSet attr)
                    throws BadLocationException {
                // 检查每个字符是否合法
                if (string != null) {
                    for (char c : string.toCharArray()) {
                        if (!Character.isDigit(c) && c != '.') {
                            return; // 拒绝整个输入，保持原文本不变
                        }
                    }
                }
                
                String currentText = fb.getDocument().getText(0, fb.getDocument().getLength());
                String newText = currentText.substring(0, offset) + string + currentText.substring(offset);
                if (isValidIPInput(newText)) {
                    super.insertString(fb, offset, string, attr);
                }
                // 如果不合法，什么都不做，保持原文本
            }
            
            @Override
            public void replace(FilterBypass fb, int offset, int length, String text, AttributeSet attrs)
                    throws BadLocationException {
                // 允许删除操作
                if (text == null || text.isEmpty()) {
                    super.replace(fb, offset, length, text, attrs);
                    return;
                }
                
                // 检查每个字符是否合法
                for (char c : text.toCharArray()) {
                    if (!Character.isDigit(c) && c != '.') {
                        return; // 拒绝整个输入，保持原文本不变
                    }
                }
                
                String currentText = fb.getDocument().getText(0, fb.getDocument().getLength());
                String newText = currentText.substring(0, offset) + text + currentText.substring(offset + length);
                if (isValidIPInput(newText)) {
                    super.replace(fb, offset, length, text, attrs);
                }
                // 如果不合法，什么都不做，保持原文本
            }
            
            @Override
            public void remove(FilterBypass fb, int offset, int length) throws BadLocationException {
                super.remove(fb, offset, length);
            }
            
            /**
             * 验证是否是有效的IP地址输入
             * 允许输入过程中的部分IP地址
             */
            private boolean isValidIPInput(String text) {
                if (text.isEmpty()) return true;
                
                // 不允许以点开头
                if (text.startsWith(".")) return false;
                
                // 不允许连续的点
                if (text.contains("..")) return false;
                
                // 不允许以点结尾后还有点
                if (text.endsWith("..")) return false;
                
                // 分割成段（保留空字符串）
                String[] parts = text.split("\\.", -1);
                
                // 最多4段
                if (parts.length > 4) return false;
                
                // 检查每一段
                for (int i = 0; i < parts.length; i++) {
                    String part = parts[i];
                    
                    // 如果是空的
                    if (part.isEmpty()) {
                        // 最后一段可以为空（刚输入了点）
                        if (i == parts.length - 1 && text.endsWith(".")) {
                            continue;
                        }
                        // 中间段不能为空
                        if (i < parts.length - 1) {
                            return false;
                        }
                    } else {
                        // 每段最多3位数字
                        if (part.length() > 3) return false;
                        
                        // 必须是数字
                        try {
                            int value = Integer.parseInt(part);
                            // 范围0-255
                            if (value > 255) return false;
                            // 不允许前导零（除了单独的0）
                            if (part.length() > 1 && part.startsWith("0")) return false;
                        } catch (NumberFormatException e) {
                            return false;
                        }
                    }
                }
                
                return true;
            }
        });
        
        // 添加键盘监听器，阻止非法字符输入
        field.addKeyListener(new KeyAdapter() {
            @Override
            public void keyTyped(KeyEvent e) {
                char c = e.getKeyChar();
                // 只允许数字、点号和控制字符
                if (!Character.isDigit(c) && c != '.' && !Character.isISOControl(c)) {
                    e.consume(); // 完全阻止输入
                }
            }
        });
        
        // 添加输入法监听器，阻止中文输入法输入
        field.addInputMethodListener(new InputMethodListener() {
            @Override
            public void inputMethodTextChanged(InputMethodEvent event) {
                // 阻止所有输入法文本
                event.consume();
            }
            
            @Override
            public void caretPositionChanged(InputMethodEvent event) {
                // 不需要处理
            }
        });
        
        return field;
    }
}
