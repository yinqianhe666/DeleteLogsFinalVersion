package com.yungotec;

import org.apache.logging.log4j.Logger;

import javax.swing.*;
import javax.swing.border.TitledBorder;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.util.concurrent.atomic.AtomicLong;

/**
 * FTP文件删除应用程序主界面
 * 模仿TotalCommander的删除效果
 */
public class DeleteLogsApp extends JFrame implements com.yungotec.LogManager.LogListener {
    private final com.yungotec.LogManager logManager = com.yungotec.LogManager.getInstance();
    private static final Logger logger = org.apache.logging.log4j.LogManager.getLogger(DeleteLogsApp.class);
    
    // 组件
    private JButton btnStart;
    private JButton btnConfig;
    private JProgressBar progressBar;
    private JLabel lblStatus;
    private JLabel lblProgress;
    private JTextPane txtLog;
    private JScrollPane scrollPane;
    private JLabel lblConnectionStatus;
    private JLabel lblStats;
    
    // 进度跟踪
    private volatile int totalItemsToProcess = 0;
    private volatile int currentItemsProcessed = 0;
    private volatile String currentTask = "";
    
    // 业务对象
    private FtpConnectionManager connectionManager;
    private DeletionTaskManager taskManager;
    private AtomicLong totalFilesDeleted;
    private AtomicLong totalDirsDeleted;
    
    // 状态
    private boolean isRunning = false;
    
    public DeleteLogsApp() {
        initializeComponents();
        setupLayout();
        setupEventHandlers();
        
        // 订阅日志管理器
        logManager.addListener(this);
        initializeBusinessObjects();
        updateUI();
        
        // 设置窗口属性
        setTitle("FTP文件删除工具");
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        setSize(800, 600);
        setLocationRelativeTo(null);
        setResizable(true);
        
        // 设置窗口图标
        try {
            ImageIcon icon = new ImageIcon(getClass().getResource("/delete_Icon.png"));
            setIconImage(icon.getImage());
        } catch (Exception e) {
            logger.warn("无法加载窗口图标: " + e.getMessage());
        }
    }
    
    /**
     * 初始化组件
     */
    private void initializeComponents() {
        // 按钮
        btnStart = new JButton("开始删除");
        btnConfig = new JButton("配置");
        
        // 进度条 - 增强视觉效果
        progressBar = new JProgressBar(0, 100);
        progressBar.setStringPainted(true);
        progressBar.setString("就绪");
        progressBar.setPreferredSize(new Dimension(0, 25));  // 稍微增加高度
        
        // 设置进度条颜色（绿色主题）
        progressBar.setForeground(new Color(76, 175, 80));  // Material绿色
        progressBar.setBackground(new Color(240, 240, 240));
        
        // 状态标签
        lblStatus = new JLabel("状态: 就绪");
        lblProgress = new JLabel("进度: 0%");
        lblConnectionStatus = new JLabel("连接状态: 未连接");
        lblStats = new JLabel("统计: 0 个文件, 0 个目录");
        
        // 日志文本区域
        txtLog = new JTextPane();
        txtLog.setEditable(false);
        txtLog.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        txtLog.setBackground(Color.BLACK);
        txtLog.setForeground(Color.GREEN);
        
        // 滚动面板
        scrollPane = new JScrollPane(txtLog);
        scrollPane.setVerticalScrollBarPolicy(JScrollPane.VERTICAL_SCROLLBAR_ALWAYS);
        scrollPane.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED);
        
        // 初始化计数器
        totalFilesDeleted = new AtomicLong(0);
        totalDirsDeleted = new AtomicLong(0);
    }
    
    /**
     * 设置布局
     */
    private void setupLayout() {
        setLayout(new BorderLayout());
        
        // 顶部面板 - 控制按钮和状态
        JPanel topPanel = new JPanel(new BorderLayout());
        topPanel.setBorder(new TitledBorder("控制面板"));
        
        // 按钮面板 - 使用BorderLayout让配置按钮在右边
        JPanel buttonPanel = new JPanel(new BorderLayout());
        JPanel leftButtons = new JPanel(new FlowLayout(FlowLayout.LEFT));
        leftButtons.add(btnStart);
        JPanel rightButtons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        rightButtons.add(btnConfig);
        buttonPanel.add(leftButtons, BorderLayout.WEST);
        buttonPanel.add(rightButtons, BorderLayout.EAST);
        
        // 状态面板
        JPanel statusPanel = new JPanel(new GridLayout(2, 2, 5, 5));
        statusPanel.add(lblStatus);
        statusPanel.add(lblProgress);
        statusPanel.add(lblConnectionStatus);
        statusPanel.add(lblStats);
        
        topPanel.add(buttonPanel, BorderLayout.NORTH);
        topPanel.add(progressBar, BorderLayout.CENTER);
        topPanel.add(statusPanel, BorderLayout.SOUTH);
        
        // 中间面板 - 日志显示
        JPanel logPanel = new JPanel(new BorderLayout());
        logPanel.setBorder(new TitledBorder("日志信息"));
        logPanel.add(scrollPane, BorderLayout.CENTER);
        
        add(topPanel, BorderLayout.NORTH);
        add(logPanel, BorderLayout.CENTER);
    }
    
    /**
     * 设置事件处理器
     */
    private void setupEventHandlers() {
        btnStart.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                startDeletion();
            }
        });
        
        btnConfig.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                openConfigDialog();
            }
        });
    }
    
    /**
     * 初始化业务对象
     */
    private void initializeBusinessObjects() {
        connectionManager = new FtpConnectionManager();
        taskManager = new DeletionTaskManager(connectionManager);
        
        // 设置任务管理器的进度回调
        taskManager.setProgressCallback(new DeletionTaskManager.ProgressCallback() {
            @Override
            public void onTaskStarted(String taskName) {
                SwingUtilities.invokeLater(() -> {
                    appendLog("开始任务: " + taskName);
                    lblStatus.setText("状态: 执行中 - " + taskName);
                });
            }
            
            @Override
            public void onTaskCompleted(String taskName, boolean success) {
                SwingUtilities.invokeLater(() -> {
                    String status = success ? "完成" : "失败";
                    Color color = success ? Color.GREEN : Color.RED;
                    appendLog("任务" + status + ": " + taskName, color);
                    
                    // 更新进度条
                    int progress = taskManager.getProgress();
                    progressBar.setValue(progress);
                    progressBar.setString(progress + "%");
                    lblProgress.setText("进度: " + progress + "%");
                });
            }
            
            @Override
            public void onFileDeleted(String filePath) {
                SwingUtilities.invokeLater(() -> {
                    totalFilesDeleted.incrementAndGet();
                    appendLog("删除文件: " + filePath);
                    updateStats();
                });
            }
            
            @Override
            public void onDirectoryDeleted(String dirPath) {
                SwingUtilities.invokeLater(() -> {
                    totalDirsDeleted.incrementAndGet();
                    appendLog("删除目录: " + dirPath);
                    updateStats();
                });
            }
            
            @Override
            public void onError(String taskName, String error) {
                SwingUtilities.invokeLater(() -> {
                    appendLog("错误 [" + taskName + "]: " + error, Color.RED);
                });
            }
            
            @Override
            public void onProgressUpdate(int completed, int total, long filesDeleted, long dirsDeleted) {
                SwingUtilities.invokeLater(() -> {
                    int progress = total > 0 ? (completed * 100) / total : 0;
                    progressBar.setValue(progress);
                    progressBar.setString(progress + "%");
                    lblProgress.setText("进度: " + progress + "%");
                });
            }
            
            @Override
            public void onAllTasksCompleted() {
                SwingUtilities.invokeLater(() -> {
                    isRunning = false;
                    updateUI();
                    
                    // 确保进度条设置为100%
                    progressBar.setValue(100);
                    progressBar.setString("100%");
                    lblProgress.setText("进度: 100%");
                    
                    // 检查是否有连接错误
                    boolean hasConnectionError = false;
                    try {
                        // 尝试连接FTP服务器检查连接状态
                        FtpConnectionManager testConnection = new FtpConnectionManager();
                        if (!testConnection.connect()) {
                            hasConnectionError = true;
                        } else {
                            testConnection.disconnect();
                        }
                    } catch (Exception e) {
                        hasConnectionError = true;
                    }
                    
                    if (hasConnectionError) {
                        // 连接失败，显示错误对话框
                        appendLog("FTP连接失败，请检查网络连接！", Color.RED);
                        lblStatus.setText("状态: 连接失败");
                        progressBar.setString("连接失败");
                        
                        JOptionPane.showMessageDialog(DeleteLogsApp.this,
                            "请检查客户端是否连接！\n" +
                            "FTP服务器连接失败，无法完成删除操作。",
                            "连接错误",
                            JOptionPane.ERROR_MESSAGE);
                        
                        // 点击确定后重置连接状态为准备
                        lblConnectionStatus.setText("连接状态: 未连接");
                    } else {
                        // 连接正常，显示完成信息
                        appendLog("所有删除任务已完成！");
                        lblStatus.setText("状态: 完成");
                        progressBar.setString("完成");
                        
                        // 显示完成对话框
                        JOptionPane.showMessageDialog(DeleteLogsApp.this,
                            "删除操作已完成！\n" +
                            "共删除 " + totalFilesDeleted.get() + " 个文件，" + 
                            totalDirsDeleted.get() + " 个目录",
                            "删除完成",
                            JOptionPane.INFORMATION_MESSAGE);
                    }
                });
            }
            
            @Override
            public void onConnectionLost() {
                SwingUtilities.invokeLater(() -> {
                    isRunning = false;
                    updateUI();
                    appendLog("FTP连接丢失！", Color.RED);
                    lblConnectionStatus.setText("连接状态: 断开");
                    lblStatus.setText("状态: 连接断开");
                    
                    // 显示错误对话框
                    JOptionPane.showMessageDialog(DeleteLogsApp.this,
                        "FTP连接已断开，请检查网络连接！",
                        "连接错误",
                        JOptionPane.ERROR_MESSAGE);
                });
            }
            
            @Override
            public void onFileSkipped(String path, String reason) {
                SwingUtilities.invokeLater(() -> {
                    appendLog("跳过: " + path + " (原因: " + reason + ")", Color.ORANGE);
                    // 仍然更新进度，跳过的项也算作已处理
                    currentItemsProcessed++;
                    updateProgressDisplay();
                });
            }
        });
    }
    
    /**
     * 开始删除操作
     */
    private void startDeletion() {
        if (isRunning) {
            return;
        }
        
        // 清空日志区域
        try {
            txtLog.getDocument().remove(0, txtLog.getDocument().getLength());
        } catch (Exception e) {
            // 忽略清空错误
        }
        
        // 禁用开始按钮，防止重复点击
        btnStart.setEnabled(false);
        btnStart.setText("正在执行...");
        
        // 先读取配置文件
        ConfigManager configManager = new ConfigManager();
        ConfigManager.AppConfig config = configManager.loadConfig();
        
        // 检查配置是否存在
        if (config == null) {
            JOptionPane.showMessageDialog(this,
                "配置文件不存在或格式错误！\n请点击\"配置\"按钮设置参数。",
                "配置错误",
                JOptionPane.ERROR_MESSAGE);
            btnStart.setEnabled(true);
            btnStart.setText("开始删除");
            return;
        }
        
        // 检查配置是否有效
        if (config.ftpConnection.host.isEmpty() || config.ftpConnection.port <= 0) {
            JOptionPane.showMessageDialog(this,
                "FTP连接配置无效！\n请检查配置文件。",
                "配置错误",
                JOptionPane.ERROR_MESSAGE);
            btnStart.setEnabled(true);
            btnStart.setText("开始删除");
            return;
        }
        
        // 检查是否有删除任务
        if (config.deletionTargets.clearDirectories.isEmpty() && 
            config.deletionTargets.deleteFiles.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                "没有配置任何删除任务！\n请在配置中添加要删除的目录或文件。",
                "配置错误",
                JOptionPane.ERROR_MESSAGE);
            btnStart.setEnabled(true);
            btnStart.setText("开始删除");
            return;
        }
        
        // 更新FTP连接参数
        connectionManager.updateConfig(
            config.ftpConnection.host,
            config.ftpConnection.port,
            config.ftpConnection.username,
            config.ftpConnection.password,
            config.ftpConnection.connectTimeout * 1000,  // 秒转毫秒
            config.ftpConnection.dataTimeout * 1000,     // 秒转毫秒
            config.ftpConnection.retryAttempts,
            config.ftpConnection.retryDelay * 1000       // 秒转毫秒
        );
        
        // 设置连接进度回调
        connectionManager.setProgressCallback(new FtpConnectionManager.ConnectionProgressCallback() {
            @Override
            public void onConnectionAttempt(int attempt, int maxAttempts) {
                SwingUtilities.invokeLater(() -> {
                    appendLog(String.format("正在连接FTP服务器 %s:%d (第%d次尝试，共%d次)...", 
                        config.ftpConnection.host, config.ftpConnection.port, attempt, maxAttempts));
                });
            }
            
            @Override
            public void onConnectionFailed(int attempt, String error) {
                SwingUtilities.invokeLater(() -> {
                    appendLog(String.format("第%d次连接失败: %s", attempt, error), Color.RED);
                });
            }
            
            @Override
            public void onConnectionSuccess() {
                SwingUtilities.invokeLater(() -> {
                    appendLog("FTP连接成功！", Color.GREEN);
                });
            }
        });
        
        // 检查FTP连接 - 在后台线程执行
        if (!connectionManager.isConnected()) {
            appendLog("开始连接FTP服务器...");
            lblConnectionStatus.setText("连接状态: 连接中...");
            
            // 在后台线程执行连接操作
            new SwingWorker<Boolean, Void>() {
                @Override
                protected Boolean doInBackground() throws Exception {
                    // 在后台线程中执行连接
                    return connectionManager.connect();
                }
                
                @Override
                protected void done() {
                    try {
                        boolean connected = get();
                        if (!connected) {
                            appendLog("FTP连接失败，已尝试所有重试次数！", Color.RED);
                            lblConnectionStatus.setText("连接状态: 连接失败");
                            JOptionPane.showMessageDialog(DeleteLogsApp.this,
                                "FTP服务器连接失败！\n请检查网络和配置。",
                                "连接错误",
                                JOptionPane.ERROR_MESSAGE);
                            lblConnectionStatus.setText("连接状态: 未连接");
                            btnStart.setEnabled(true);
                            btnStart.setText("开始删除");
                        } else {
                            // 连接成功，继续执行删除任务
                            startDeletionTask(config);
                        }
                    } catch (Exception e) {
                        appendLog("连接过程出错: " + e.getMessage(), Color.RED);
                        btnStart.setEnabled(true);
                        btnStart.setText("开始删除");
                    }
                }
            }.execute();
            return;  // 先返回，等待异步连接完成
        }
        
        // 如果已经连接，直接开始删除任务
        startDeletionTask(config);
    }
    
    /**
     * 启动删除任务
     */
    private void startDeletionTask(ConfigManager.AppConfig config) {
        appendLog("开始执行删除操作...");
        appendLog("配置来源: config/app-config.json");
        appendLog("----------------------------------------");
        
        // 显示删除目标
        if (!config.deletionTargets.clearDirectories.isEmpty()) {
            appendLog("清空目录 (" + config.deletionTargets.clearDirectories.size() + "个):");
            int index = 1;
            for (ConfigManager.AppConfig.DirectoryConfig dir : config.deletionTargets.clearDirectories) {
                appendLog("  " + index++ + ". " + dir.path + 
                         (dir.keepStructure ? " (保留结构)" : " (完全清空)"));
            }
        }
        
        if (!config.deletionTargets.deleteFiles.isEmpty()) {
            appendLog("删除文件 (" + config.deletionTargets.deleteFiles.size() + "个):");
            int index = 1;
            for (String file : config.deletionTargets.deleteFiles) {
                appendLog("  " + index++ + ". " + file);
            }
        }
        
        appendLog("----------------------------------------");
        
        // 重置计数器和进度
        totalFilesDeleted.set(0);
        totalDirsDeleted.set(0);
        currentItemsProcessed = 0;
        totalItemsToProcess = config.deletionTargets.clearDirectories.size() * 100 +  // 估算每个目录100个项
                              config.deletionTargets.deleteFiles.size();  // 加上文件数
        
        // 初始化进度条
        progressBar.setValue(0);
        progressBar.setString("0% - 正在初始化...");
        lblProgress.setText("进度: 0/" + totalItemsToProcess + " (0%)");
        lblStatus.setText("状态: 正在启动删除任务...");
        
        // 传递配置给任务管理器并开始删除
        taskManager.setConfig(config);
        if (taskManager.startDeletion()) {
            isRunning = true;
            updateUI();
            lblConnectionStatus.setText("连接状态: 已连接");
            lblStatus.setText("状态: 正在删除...");
        } else {
            appendLog("启动删除任务失败！");
            btnStart.setEnabled(true);
            btnStart.setText("开始删除");
        }
    }
    
    
    /**
     * 更新UI状态
     */
    private void updateUI() {
        btnStart.setEnabled(!isRunning);
        
        if (!isRunning) {
            btnStart.setText("开始删除");
            progressBar.setString("就绪");
            lblStatus.setText("状态: 就绪");
        }
    }
    
    /**
     * 更新统计信息
     */
    private void updateStats() {
        lblStats.setText(String.format("统计: %d 个文件, %d 个目录", 
                        totalFilesDeleted.get(), totalDirsDeleted.get()));
    }
    
    /**
     * 实现LogListener接口，接收后端推送的日志
     */
    @Override
    public void onLog(String message, com.yungotec.LogManager.LogLevel level) {
        appendLog(message, level.getColor());
    }
    
    @Override
    public void onProgress(int current, int total, String taskName) {
        SwingUtilities.invokeLater(() -> {
            currentTask = taskName;
            if (total > 0) {
                int percentage = (current * 100) / total;
                progressBar.setValue(percentage);
                progressBar.setString(String.format("%d%% - %s", percentage, taskName));
                lblProgress.setText(String.format("进度: %d/%d (%d%%)", current, total, percentage));
            }
        });
    }
    
    @Override
    public void onFileDeleted(String filePath) {
        SwingUtilities.invokeLater(() -> {
            currentItemsProcessed++;
            totalFilesDeleted.incrementAndGet();
            updateProgressDisplay();
            updateStats();
        });
    }
    
    @Override
    public void onDirectoryDeleted(String dirPath) {
        SwingUtilities.invokeLater(() -> {
            currentItemsProcessed++;
            totalDirsDeleted.incrementAndGet();
            updateProgressDisplay();
            updateStats();
        });
    }
    
    @Override
    public void onStatsUpdate(long filesDeleted, long dirsDeleted) {
        SwingUtilities.invokeLater(() -> {
            totalFilesDeleted.set(filesDeleted);
            totalDirsDeleted.set(dirsDeleted);
            updateStats();
        });
    }
    
    private void updateProgressDisplay() {
        if (totalItemsToProcess > 0) {
            int percentage = Math.min(100, (currentItemsProcessed * 100) / totalItemsToProcess);
            progressBar.setValue(percentage);
            
            // 显示详细进度信息
            String fileName = currentTask.length() > 40 ? 
                "..." + currentTask.substring(currentTask.length() - 37) : currentTask;
            progressBar.setString(String.format("%d%% - %s", percentage, fileName));
            
            lblProgress.setText(String.format("进度: %d/%d 项 (%d%%)", 
                currentItemsProcessed, totalItemsToProcess, percentage));
            
            // 动态更新状态
            if (percentage < 100) {
                lblStatus.setText(String.format("状态: 正在删除... (%d%%)", percentage));
            }
        }
    }
    
    /**
     * 添加日志信息
     * @param message 日志消息
     */
    private void appendLog(String message) {
        appendLog(message, Color.GREEN);
    }
    
    /**
     * 添加日志信息（带颜色）
     * @param message 日志消息
     * @param color 文字颜色
     */
    private void appendLog(String message, Color color) {
        String timestamp = java.time.LocalTime.now().toString();
        String logMessage = String.format("[%s] %s%n", timestamp, message);
        
        try {
            javax.swing.text.StyledDocument doc = txtLog.getStyledDocument();
            javax.swing.text.Style style = txtLog.addStyle("colored", null);
            javax.swing.text.StyleConstants.setForeground(style, color);
            
            doc.insertString(doc.getLength(), logMessage, style);
            txtLog.setCaretPosition(doc.getLength());
        } catch (Exception e) {
            // 如果彩色文本失败，使用普通文本
            try {
                javax.swing.text.StyledDocument doc = txtLog.getStyledDocument();
                doc.insertString(doc.getLength(), logMessage, null);
                txtLog.setCaretPosition(doc.getLength());
            } catch (Exception ex) {
                // 最后的备用方案
                System.out.println(logMessage);
            }
        }
    }
    
    /**
     * 打开配置对话框
     */
    private void openConfigDialog() {
        ConfigDialog dialog = new ConfigDialog(this);
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);
    }
    
    /**
     * 主方法
     */
    public static void main(String[] args) {
        // 设置系统外观
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Exception e) {
            logger.warn("无法设置系统外观", e);
        }
        
        // 启动应用程序
        SwingUtilities.invokeLater(() -> {
            try {
                new DeleteLogsApp().setVisible(true);
            } catch (Exception e) {
                logger.error("启动应用程序失败", e);
                JOptionPane.showMessageDialog(null,
                    "启动应用程序失败: " + e.getMessage(),
                    "错误",
                    JOptionPane.ERROR_MESSAGE);
            }
        });
    }
    
    
    /**
     * 窗口关闭时的清理工作
     */
    @Override
    protected void processWindowEvent(java.awt.event.WindowEvent e) {
        if (e.getID() == java.awt.event.WindowEvent.WINDOW_CLOSING) {
            if (isRunning) {
                int result = JOptionPane.showConfirmDialog(this,
                    "删除操作正在进行中，确定要退出吗？",
                    "确认退出",
                    JOptionPane.YES_NO_OPTION,
                    JOptionPane.WARNING_MESSAGE);
                
                if (result == JOptionPane.YES_OPTION) {
                    taskManager.shutdown();
                    connectionManager.disconnect();
                    System.exit(0);
                }
            } else {
                taskManager.shutdown();
                connectionManager.disconnect();
                System.exit(0);
            }
        } else {
            super.processWindowEvent(e);
        }
    }
}
