package com.yungotec;

import java.awt.Color;
import java.util.ArrayList;
import java.util.List;
import javax.swing.SwingUtilities;

/**
 * 集中式日志管理器
 * 使用观察者模式，后端推送日志，前端订阅接收
 */
public class LogManager {
    private static LogManager instance;
    private final List<LogListener> listeners = new ArrayList<>();
    
    /**
     * 日志监听器接口
     */
    public interface LogListener {
        void onLog(String message, LogLevel level);
        void onProgress(int current, int total, String taskName);
        void onFileDeleted(String filePath);
        void onDirectoryDeleted(String dirPath);
        void onStatsUpdate(long filesDeleted, long dirsDeleted);
    }
    
    /**
     * 日志级别
     */
    public enum LogLevel {
        INFO(Color.BLACK),
        SUCCESS(Color.GREEN),
        WARNING(new Color(255, 140, 0)), // 橙色
        ERROR(Color.RED);
        
        private final Color color;
        
        LogLevel(Color color) {
            this.color = color;
        }
        
        public Color getColor() {
            return color;
        }
    }
    
    private LogManager() {
        // 私有构造函数，单例模式
    }
    
    /**
     * 获取单例实例
     */
    public static synchronized LogManager getInstance() {
        if (instance == null) {
            instance = new LogManager();
        }
        return instance;
    }
    
    /**
     * 添加日志监听器（订阅）
     */
    public void addListener(LogListener listener) {
        synchronized (listeners) {
            if (!listeners.contains(listener)) {
                listeners.add(listener);
            }
        }
    }
    
    /**
     * 移除日志监听器（取消订阅）
     */
    public void removeListener(LogListener listener) {
        synchronized (listeners) {
            listeners.remove(listener);
        }
    }
    
    /**
     * 推送日志消息
     */
    private void pushLog(String message, LogLevel level) {
        // 确保在EDT线程中通知UI监听器
        SwingUtilities.invokeLater(() -> {
            synchronized (listeners) {
                for (LogListener listener : listeners) {
                    listener.onLog(message, level);
                }
            }
        });
    }
    
    /**
     * 记录信息日志
     */
    public void info(String message) {
        pushLog(message, LogLevel.INFO);
    }
    
    /**
     * 记录信息日志（带格式化）
     */
    public void info(String format, Object... args) {
        pushLog(String.format(format, args), LogLevel.INFO);
    }
    
    /**
     * 记录成功日志
     */
    public void success(String message) {
        pushLog(message, LogLevel.SUCCESS);
    }
    
    /**
     * 记录成功日志（带格式化）
     */
    public void success(String format, Object... args) {
        pushLog(String.format(format, args), LogLevel.SUCCESS);
    }
    
    /**
     * 记录警告日志
     */
    public void warning(String message) {
        pushLog(message, LogLevel.WARNING);
    }
    
    /**
     * 记录警告日志（带格式化）
     */
    public void warning(String format, Object... args) {
        pushLog(String.format(format, args), LogLevel.WARNING);
    }
    
    /**
     * 记录错误日志
     */
    public void error(String message) {
        pushLog(message, LogLevel.ERROR);
    }
    
    /**
     * 记录错误日志（带格式化）
     */
    public void error(String format, Object... args) {
        pushLog(String.format(format, args), LogLevel.ERROR);
    }
    
    /**
     * 记录连接尝试
     */
    public void connectionAttempt(String host, int port, int attempt, int maxAttempts) {
        info("正在连接FTP服务器 %s:%d (第%d次尝试，共%d次)...", host, port, attempt, maxAttempts);
    }
    
    /**
     * 记录连接失败
     */
    public void connectionFailed(int attempt, String error) {
        error("第%d次连接失败: %s", attempt, error);
    }
    
    /**
     * 记录连接成功
     */
    public void connectionSuccess() {
        success("FTP连接成功！");
    }
    
    /**
     * 推送进度更新
     */
    public void updateProgress(int current, int total, String taskName) {
        SwingUtilities.invokeLater(() -> {
            synchronized (listeners) {
                for (LogListener listener : listeners) {
                    listener.onProgress(current, total, taskName);
                }
            }
        });
    }
    
    /**
     * 推送文件删除事件
     */
    public void fileDeleted(String filePath) {
        info("删除文件: " + filePath);
        SwingUtilities.invokeLater(() -> {
            synchronized (listeners) {
                for (LogListener listener : listeners) {
                    listener.onFileDeleted(filePath);
                }
            }
        });
    }
    
    /**
     * 推送目录删除事件
     */
    public void directoryDeleted(String dirPath) {
        info("删除目录: " + dirPath);
        SwingUtilities.invokeLater(() -> {
            synchronized (listeners) {
                for (LogListener listener : listeners) {
                    listener.onDirectoryDeleted(dirPath);
                }
            }
        });
    }
    
    /**
     * 推送统计更新
     */
    public void updateStats(long filesDeleted, long dirsDeleted) {
        SwingUtilities.invokeLater(() -> {
            synchronized (listeners) {
                for (LogListener listener : listeners) {
                    listener.onStatsUpdate(filesDeleted, dirsDeleted);
                }
            }
        });
    }
}
