package com.yungotec;

import org.apache.logging.log4j.Logger;

import javax.swing.*;
import javax.swing.border.TitledBorder;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.TimeUnit;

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
    
    // 业务对象
    private FtpConnectionManager connectionManager;
    private DeletionTaskManager taskManager;
    private AtomicLong totalFilesDeleted;
    private AtomicLong totalDirsDeleted;
    
    // 状态
    private boolean isRunning = false;
    private boolean closing = false;
    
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
                SwingUtilities.invokeLater(() -> appendLog(
                        "任务" + (success ? "完成" : "失败") + ": " + taskName,
                        success ? Color.GREEN : Color.RED));
            }

            @Override
            public void onFileDeleted(String filePath) {
                SwingUtilities.invokeLater(() -> appendLog("删除文件: " + filePath));
            }

            @Override
            public void onDirectoryDeleted(String dirPath) {
                SwingUtilities.invokeLater(() -> appendLog("删除目录: " + dirPath));
            }

            @Override
            public void onError(String taskName, String error) {
                SwingUtilities.invokeLater(() -> appendLog("错误 [" + taskName + "]: " + error, Color.RED));
            }

            @Override
            public void onProgressUpdate(int completed, int total, long filesDeleted, long dirsDeleted) {
                SwingUtilities.invokeLater(() -> {
                    totalFilesDeleted.set(filesDeleted);
                    totalDirsDeleted.set(dirsDeleted);
                    updateStats();
                    int progress = total > 0 ? completed * 100 / total : 0;
                    progressBar.setValue(progress);
                    progressBar.setString(progress + "%");
                    lblProgress.setText(String.format("进度: %d/%d (%d%%)", completed, total, progress));
                });
            }

            @Override
            public void onAllTasksCompleted() {
                // 使用携带真实结果的 onBatchCompleted，不能将任务结束等同于全部成功。
            }

            @Override
            public void onBatchCompleted(DeletionTaskManager.BatchResult result) {
                SwingUtilities.invokeLater(() -> finishDeletion(result));
            }

            @Override
            public void onConnectionLost() {
                SwingUtilities.invokeLater(() -> {
                    appendLog("FTP连接失败，未完成的任务已停止。", Color.RED);
                    lblConnectionStatus.setText("连接状态: 断开");
                });
            }

            @Override
            public void onFileSkipped(String path, String reason) {
                SwingUtilities.invokeLater(() -> appendLog("跳过: " + path + " (原因: " + reason + ")", Color.ORANGE));
            }
        });
    }

    private void finishDeletion(DeletionTaskManager.BatchResult result) {
        isRunning = false;
        if (closing) {
            return;
        }
        updateUI();
        totalFilesDeleted.set(result.getFilesDeleted());
        totalDirsDeleted.set(result.getDirsDeleted());
        updateStats();
        lblConnectionStatus.setText("连接状态: 未连接");
        int progress = result.getTotalTasks() > 0
                ? result.getCompletedTasks() * 100 / result.getTotalTasks() : 0;
        progressBar.setValue(progress);
        lblProgress.setText(String.format("进度: %d/%d (%d%%)",
                result.getCompletedTasks(), result.getTotalTasks(), progress));
        String stats = "共删除 " + result.getFilesDeleted() + " 个文件，" + result.getDirsDeleted() + " 个目录";
        if (result.isSuccess()) {
            appendLog("所有删除任务已完成！");
            lblStatus.setText("状态: 完成");
            progressBar.setString("完成");
            JOptionPane.showMessageDialog(this, "删除操作已完成！\n" + stats,
                    "删除完成", JOptionPane.INFORMATION_MESSAGE);
        } else {
            String status = result.isCancelled() ? "已取消"
                    : result.isConnectionFailed() ? "连接失败" : "存在失败";
            lblStatus.setText("状态: " + status);
            progressBar.setString(status);
            String details = "失败 " + result.getFailedTasks() + " 个任务，未完成 "
                    + result.getUncompletedTasks() + " 个任务";
            appendLog("删除操作未全部完成: " + details, Color.RED);
            result.getFailures().forEach((path, reason) -> appendLog(path + ": " + reason, Color.RED));
            JOptionPane.showMessageDialog(this, "删除操作未全部完成！\n" + stats + "\n" + details,
                    "删除未完成", JOptionPane.ERROR_MESSAGE);
        }
    }

    /**
     * 开始删除操作
     */
    private void startDeletion() {
        if (isRunning || closing) {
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
        if (config.ftpConnection == null || config.ftpConnection.host == null
                || config.ftpConnection.host.isEmpty() || config.ftpConnection.port <= 0) {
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
        
        // 设置连接进度回调
        connectionManager.setProgressCallback(new FtpConnectionManager.ConnectionProgressCallback() {
            @Override
            public void onConnectionAttempt(int attempt, int maxAttempts) {
                SwingUtilities.invokeLater(() -> {
                    appendLog(String.format("正在连接FTP服务器 %s:%d (第%d次尝试，最多%d次)...",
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
                    lblConnectionStatus.setText("连接状态: 已连接");
                    lblStatus.setText("状态: 正在删除...");
                });
            }
        });
        
        // 连接和整批删除由同一个后台工作线程执行。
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
        updateStats();
        int totalTasks = config.deletionTargets.clearDirectories.size()
                + (config.deletionTargets.deleteFiles.isEmpty() ? 0 : 1);

        // 初始化进度条
        progressBar.setValue(0);
        progressBar.setString("0% - 正在初始化...");
        lblProgress.setText("进度: 0/" + totalTasks + " (0%)");
        lblStatus.setText("状态: 正在启动删除任务...");
        
        // 传递配置给任务管理器并开始删除
        taskManager.setConfig(config);
        isRunning = true;
        updateUI();
        if (taskManager.startDeletion()) {
            lblConnectionStatus.setText("连接状态: 连接中...");
            lblStatus.setText("状态: 正在连接FTP服务器...");
        } else {
            isRunning = false;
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
    
    // 删除统计和进度统一使用任务管理器的批次累计值，避免日志事件重复计数。
    @Override
    public void onProgress(int current, int total, String taskName) { }

    @Override
    public void onFileDeleted(String filePath) { }

    @Override
    public void onDirectoryDeleted(String dirPath) { }

    @Override
    public void onStatsUpdate(long filesDeleted, long dirsDeleted) { }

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
        if (e.getID() != java.awt.event.WindowEvent.WINDOW_CLOSING) {
            super.processWindowEvent(e);
            return;
        }
        if (closing) {
            return;
        }
        if (isRunning) {
            int result = JOptionPane.showConfirmDialog(this,
                    "删除操作正在进行中，确定要退出吗？", "确认退出",
                    JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
            if (result != JOptionPane.YES_OPTION) {
                return;
            }
        }
        closing = true;
        btnStart.setEnabled(false);
        btnConfig.setEnabled(false);
        lblStatus.setText("状态: 正在关闭...");
        taskManager.shutdown();
        new SwingWorker<Void, Void>() {
            @Override
            protected Void doInBackground() throws InterruptedException {
                while (!taskManager.awaitTermination(1, TimeUnit.SECONDS)) {
                    // FTP 超时后，工作线程在 finally 中断开会话；EDT 保持响应。
                }
                return null;
            }

            @Override
            protected void done() {
                logManager.removeListener(DeleteLogsApp.this);
                dispose();
                System.exit(0);
            }
        }.execute();
    }
}
