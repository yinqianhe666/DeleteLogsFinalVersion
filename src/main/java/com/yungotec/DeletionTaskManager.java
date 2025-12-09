package com.yungotec;

import org.apache.commons.net.ftp.FTPClient;
import org.apache.commons.net.ftp.FTPFile;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.List;
import java.util.ArrayList;
import java.io.IOException;

/**
 * 删除任务管理器
 * 负责管理多个删除任务的并发执行
 */
public class DeletionTaskManager {
    private static final Logger logger = LogManager.getLogger(DeletionTaskManager.class);
    
    // 配置数据
    private ConfigManager.AppConfig config;
    
    // 要删除的目录配置（默认值，将被配置覆盖）
    private static final String[] CLEAR_DIRECTORIES = {
        "/app/compact",
        "/app/COMTRADE", 
        "/app/COMTRADE_CN",
        "/app/COMTRADE_FHZ",
        "/app/HISTORY",
        "/app/data/data"
    };
    private static final String LOG_FILES_DIRECTORY = "/app/data";
    
    private final FtpConnectionManager connectionManager;
    private final ExecutorService executorService;
    private final AtomicBoolean isRunning;
    private final AtomicBoolean connectionFailed;
    private final AtomicInteger completedTasks;
    private final AtomicInteger totalTasks;
    private final List<Future<?>> runningTasks;
    private final Object lock = new Object();
    
    // 进度回调接口
    public interface ProgressCallback {
        void onTaskStarted(String taskName);
        void onTaskCompleted(String taskName, boolean success);
        void onFileDeleted(String filePath);
        void onDirectoryDeleted(String dirPath);
        void onFileSkipped(String path, String reason);  // 新增：文件或目录跳过
        void onError(String taskName, String error);
        void onProgressUpdate(int completed, int total, long filesDeleted, long dirsDeleted);
        void onAllTasksCompleted();
        void onConnectionLost();
    }
    
    private ProgressCallback progressCallback;
    
    public DeletionTaskManager(FtpConnectionManager connectionManager) {
        this.connectionManager = connectionManager;
        this.executorService = Executors.newFixedThreadPool(7, r -> {
            Thread t = new Thread(r, "DeletionTask-" + System.currentTimeMillis());
            t.setDaemon(true);
            return t;
        });
        this.isRunning = new AtomicBoolean(false);
        this.connectionFailed = new AtomicBoolean(false);
        this.completedTasks = new AtomicInteger(0);
        this.totalTasks = new AtomicInteger(0);
        this.runningTasks = new ArrayList<>();
    }
    
    /**
     * 设置进度回调
     * @param callback 进度回调接口
     */
    public void setProgressCallback(ProgressCallback callback) {
        this.progressCallback = callback;
    }
    
    /**
     * 设置配置
     */
    public void setConfig(ConfigManager.AppConfig config) {
        this.config = config;
    }
    
    /**
     * 开始删除任务
     * @return 是否成功启动
     */
    public boolean startDeletion() {
        synchronized (lock) {
            if (isRunning.get()) {
                logger.warn("删除任务已在运行中");
                return false;
            }
            
            // 检查FTP连接
            if (!connectionManager.isConnected()) {
                logger.info("FTP连接已断开，尝试重新连接...");
                if (!connectionManager.reconnect()) {
                    logger.error("无法重新连接FTP服务器");
                    if (progressCallback != null) {
                        progressCallback.onConnectionLost();
                    }
                    return false;
                }
            }
            
            // 检查配置
            if (config == null) {
                logger.error("没有设置配置，无法启动任务");
                return false;
            }
            
            // 检查是否有任务要执行
            boolean hasTasks = !config.deletionTargets.clearDirectories.isEmpty() || 
                               !config.deletionTargets.deleteFiles.isEmpty();
            
            if (!hasTasks) {
                logger.info("没有配置删除任务，无需执行");
                if (progressCallback != null) {
                    progressCallback.onAllTasksCompleted();
                }
                return false;
            }
            
            logger.info("开始执行删除任务");
            isRunning.set(true);
            connectionFailed.set(false);
            completedTasks.set(0);
            
            // 计算总任务数
            int taskCount = config.deletionTargets.clearDirectories.size();
            if (!config.deletionTargets.deleteFiles.isEmpty()) {
                taskCount++; // 所有文件作为一个任务
            }
            totalTasks.set(taskCount);
            
            // 清空之前的任务列表
            runningTasks.clear();
            
            // 提交清空目录任务 - 每个目录一个线程
            for (ConfigManager.AppConfig.DirectoryConfig dir : config.deletionTargets.clearDirectories) {
                Future<?> future = executorService.submit(
                    new ClearDirectoryTask(dir.path, dir.keepStructure));
                runningTasks.add(future);
            }
            
            // 提交删除文件任务 - 所有文件在一个线程中处理
            if (!config.deletionTargets.deleteFiles.isEmpty()) {
                Future<?> future = executorService.submit(
                    new DeleteSpecificFilesTask(config.deletionTargets.deleteFiles));
                runningTasks.add(future);
            }
            
            // 启动监控线程
            executorService.submit(new TaskMonitor());
            
            return true;
        }
    }
    
    
    /**
     * 检查是否有任务在运行
     * @return 是否有任务在运行
     */
    public boolean isRunning() {
        return isRunning.get();
    }
    
    /**
     * 处理连接失败，停止所有任务
     */
    private void handleConnectionFailure() {
        synchronized (lock) {
            if (connectionFailed.compareAndSet(false, true)) {
                logger.error("检测到连接失败，停止所有任务");
                isRunning.set(false);
                
                // 取消所有运行中的任务
                for (Future<?> task : runningTasks) {
                    if (!task.isDone()) {
                        task.cancel(true);
                    }
                }
                runningTasks.clear();
                
                // 通知UI连接失败
                if (progressCallback != null) {
                    progressCallback.onConnectionLost();
                }
            }
        }
    }
    
    /**
     * 获取任务进度
     * @return 进度百分比 (0-100)
     */
    public int getProgress() {
        if (totalTasks.get() == 0) {
            return 0;
        }
        return (int) ((completedTasks.get() * 100.0) / totalTasks.get());
    }
    
    /**
     * 关闭任务管理器
     */
    public void shutdown() {
        executorService.shutdown();
        try {
            if (!executorService.awaitTermination(5, TimeUnit.SECONDS)) {
                executorService.shutdownNow();
            }
        } catch (InterruptedException e) {
            executorService.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
    
    /**
     * 清空目录任务
     */
    private class ClearDirectoryTask implements Runnable {
        private final String dirPath;
        private final boolean keepStructure;
        
        public ClearDirectoryTask(String dirPath, boolean keepStructure) {
            this.dirPath = dirPath;
            this.keepStructure = keepStructure;
        }
        
        @Override
        public void run() {
            if (progressCallback != null) {
                progressCallback.onTaskStarted("清空目录: " + dirPath);
            }
            
            try {
                // 检查是否已经连接失败
                if (connectionFailed.get()) {
                    return;
                }
                
                // 为每个任务创建独立的FTP连接
                FtpConnectionManager taskConnectionManager = new FtpConnectionManager();
                // 设置连接参数（从配置中获取）
                taskConnectionManager.updateConfig(
                    config.ftpConnection.host,
                    config.ftpConnection.port,
                    config.ftpConnection.username,
                    config.ftpConnection.password,
                    config.ftpConnection.connectTimeout * 1000,  // 秒转毫秒
                    config.ftpConnection.dataTimeout * 1000,     // 秒转毫秒
                    config.ftpConnection.retryAttempts,
                    config.ftpConnection.retryDelay * 1000       // 秒转毫秒
                );
                
                if (!taskConnectionManager.connect()) {
                    // 连接失败，立即停止所有任务
                    handleConnectionFailure();
                    return;
                }
                
                FtpFileDeleter deleter = new FtpFileDeleter(taskConnectionManager.getFtpClient());
                deleter.setProgressCallback(new FtpFileDeleter.DeletionProgressCallback() {
                    @Override
                    public void onFileDeleted(String filePath) {
                        if (progressCallback != null) {
                            progressCallback.onFileDeleted(filePath);
                        }
                    }
                    
                    @Override
                    public void onDirectoryDeleted(String dirPath) {
                        if (progressCallback != null) {
                            progressCallback.onDirectoryDeleted(dirPath);
                        }
                    }
                    
                    @Override
                    public void onError(String path, String error) {
                        if (progressCallback != null) {
                            progressCallback.onError("清空目录: " + dirPath, error);
                        }
                    }
                    
                    @Override
                    public void onProgressUpdate(long filesDeleted, long dirsDeleted) {
                        if (progressCallback != null) {
                            progressCallback.onProgressUpdate(
                                completedTasks.get(), 
                                totalTasks.get(), 
                                filesDeleted, 
                                dirsDeleted
                            );
                        }
                    }
                });
                
                // 如果启用了skipNonExistent，先检查目录是否存在
                if (config.deletionTargets.skipNonExistent) {
                    try {
                        FTPClient ftpClient = taskConnectionManager.getFtpClient();
                        String currentDir = ftpClient.printWorkingDirectory();
                        String absolutePath = dirPath.startsWith("/") ? dirPath : "/" + dirPath;
                        
                        if (!ftpClient.changeWorkingDirectory(absolutePath)) {
                            logger.info("目录不存在，已跳过: {}", dirPath);
                            com.yungotec.LogManager.getInstance().warning("跳过: {} (原因: 目录不存在)", dirPath);
                            if (progressCallback != null) {
                                progressCallback.onFileSkipped(dirPath, "目录不存在");
                                progressCallback.onTaskCompleted("清空目录: " + dirPath, true);
                            }
                            taskConnectionManager.disconnect();
                            completedTasks.incrementAndGet();  // 确保更新完成计数
                            return;
                        }
                        // 切换回原目录
                        ftpClient.changeWorkingDirectory(currentDir);
                    } catch (IOException e) {
                        logger.warn("检查目录存在性失败: {}", e.getMessage());
                    }
                }
                
                // 根据keepStructure参数决定是否保留目录结构
                boolean success = deleter.clearDirectory(dirPath, keepStructure);
                
                taskConnectionManager.disconnect();
                
                if (progressCallback != null) {
                    progressCallback.onTaskCompleted("清空目录: " + dirPath, success);
                }
                
            } catch (Exception e) {
                logger.error("清空目录任务失败: {}", dirPath, e);
                if (progressCallback != null) {
                    String errorMsg = e.getMessage();
                    if (errorMsg != null && errorMsg.contains("无法连接FTP服务器")) {
                        errorMsg = "FTP连接失败，请检查网络连接";
                    }
                    progressCallback.onError("清空目录: " + dirPath, errorMsg);
                    progressCallback.onTaskCompleted("清空目录: " + dirPath, false);
                }
            } finally {
                completedTasks.incrementAndGet();
            }
        }
    }
    
    /**
     * 删除log文件任务
     */
    private class DeleteLogFilesTask implements Runnable {
        @Override
        public void run() {
            if (progressCallback != null) {
                progressCallback.onTaskStarted("删除log文件: " + LOG_FILES_DIRECTORY);
            }
            
            try {
                // 检查是否已经连接失败
                if (connectionFailed.get()) {
                    return;
                }
                
                // 为每个任务创建独立的FTP连接
                FtpConnectionManager taskConnectionManager = new FtpConnectionManager();
                // 设置连接参数（从配置中获取）
                taskConnectionManager.updateConfig(
                    config.ftpConnection.host,
                    config.ftpConnection.port,
                    config.ftpConnection.username,
                    config.ftpConnection.password,
                    config.ftpConnection.connectTimeout * 1000,  // 秒转毫秒
                    config.ftpConnection.dataTimeout * 1000,     // 秒转毫秒
                    config.ftpConnection.retryAttempts,
                    config.ftpConnection.retryDelay * 1000       // 秒转毫秒
                );
                
                if (!taskConnectionManager.connect()) {
                    // 连接失败，立即停止所有任务
                    handleConnectionFailure();
                    return;
                }
                
                FtpFileDeleter deleter = new FtpFileDeleter(taskConnectionManager.getFtpClient());
                deleter.setProgressCallback(new FtpFileDeleter.DeletionProgressCallback() {
                    @Override
                    public void onFileDeleted(String filePath) {
                        if (progressCallback != null) {
                            progressCallback.onFileDeleted(filePath);
                        }
                    }
                    
                    @Override
                    public void onDirectoryDeleted(String dirPath) {
                        if (progressCallback != null) {
                            progressCallback.onDirectoryDeleted(dirPath);
                        }
                    }
                    
                    @Override
                    public void onError(String path, String error) {
                        if (progressCallback != null) {
                            progressCallback.onError("删除log文件: " + LOG_FILES_DIRECTORY, error);
                        }
                    }
                    
                    @Override
                    public void onProgressUpdate(long filesDeleted, long dirsDeleted) {
                        if (progressCallback != null) {
                            progressCallback.onProgressUpdate(
                                completedTasks.get(), 
                                totalTasks.get(), 
                                filesDeleted, 
                                dirsDeleted
                            );
                        }
                    }
                });
                
                boolean success = deleter.deleteLogFiles(LOG_FILES_DIRECTORY);
                
                taskConnectionManager.disconnect();
                
                if (progressCallback != null) {
                    progressCallback.onTaskCompleted("删除log文件: " + LOG_FILES_DIRECTORY, success);
                }
                
            } catch (Exception e) {
                logger.error("删除log文件任务失败: {}", LOG_FILES_DIRECTORY, e);
                if (progressCallback != null) {
                    String errorMsg = e.getMessage();
                    if (errorMsg != null && errorMsg.contains("无法连接FTP服务器")) {
                        errorMsg = "FTP连接失败，请检查网络连接";
                    }
                    progressCallback.onError("删除log文件: " + LOG_FILES_DIRECTORY, errorMsg);
                    progressCallback.onTaskCompleted("删除log文件: " + LOG_FILES_DIRECTORY, false);
                }
            } finally {
                completedTasks.incrementAndGet();
            }
        }
    }
    
    /**
     * 删除指定文件任务
     */
    private class DeleteSpecificFilesTask implements Runnable {
        private final List<String> filePaths;
        
        public DeleteSpecificFilesTask(List<String> filePaths) {
            this.filePaths = filePaths;
        }
        
        @Override
        public void run() {
            if (progressCallback != null) {
                progressCallback.onTaskStarted("删除指定文件 (" + filePaths.size() + "个)");
            }
            
            try {
                // 检查是否已经连接失败
                if (connectionFailed.get()) {
                    return;
                }
                
                // 为每个任务创建独立的FTP连接
                FtpConnectionManager taskConnectionManager = new FtpConnectionManager();
                // 设置连接参数（从配置中获取）
                taskConnectionManager.updateConfig(
                    config.ftpConnection.host,
                    config.ftpConnection.port,
                    config.ftpConnection.username,
                    config.ftpConnection.password,
                    config.ftpConnection.connectTimeout * 1000,  // 秒转毫秒
                    config.ftpConnection.dataTimeout * 1000,     // 秒转毫秒
                    config.ftpConnection.retryAttempts,
                    config.ftpConnection.retryDelay * 1000       // 秒转毫秒
                );
                
                if (!taskConnectionManager.connect()) {
                    // 连接失败，立即停止所有任务
                    handleConnectionFailure();
                    return;
                }
                
                FtpFileDeleter deleter = new FtpFileDeleter(taskConnectionManager.getFtpClient());
                deleter.setProgressCallback(new FtpFileDeleter.DeletionProgressCallback() {
                    @Override
                    public void onFileDeleted(String filePath) {
                        if (progressCallback != null) {
                            progressCallback.onFileDeleted(filePath);
                        }
                    }
                    
                    @Override
                    public void onDirectoryDeleted(String dirPath) {
                        if (progressCallback != null) {
                            progressCallback.onDirectoryDeleted(dirPath);
                        }
                    }
                    
                    @Override
                    public void onError(String path, String error) {
                        if (progressCallback != null) {
                            progressCallback.onError("删除指定文件", error);
                        }
                    }
                    
                    @Override
                    public void onProgressUpdate(long filesDeleted, long dirsDeleted) {
                        if (progressCallback != null) {
                            progressCallback.onProgressUpdate(
                                completedTasks.get(), 
                                totalTasks.get(), 
                                filesDeleted, 
                                dirsDeleted
                            );
                        }
                    }
                });
                
                // 删除每个指定的文件
                FTPClient ftpClient = taskConnectionManager.getFtpClient();
                boolean allSuccess = true;
                
                // 输出当前工作目录用于诊断
                String initialDir = ftpClient.printWorkingDirectory();
                logger.info("初始FTP工作目录: {}", initialDir);
                
                for (String filePath : filePaths) {
                    try {
                        logger.info("尝试删除文件: {}", filePath);
                        
                        // 获取文件所在的目录
                        String directory = filePath.substring(0, filePath.lastIndexOf('/'));
                        String fileName = filePath.substring(filePath.lastIndexOf('/') + 1);
                        
                        // 尝试切换到文件所在目录
                        boolean dirChanged = ftpClient.changeWorkingDirectory(directory);
                        if (dirChanged) {
                            logger.debug("已切换到目录: {}", directory);
                            
                            // 如果启用了skipNonExistent，先检查文件是否存在
                            if (config.deletionTargets.skipNonExistent) {
                                try {
                                    FTPFile[] files = ftpClient.listFiles();
                                    boolean fileExists = false;
                                    for (FTPFile file : files) {
                                        if (file.getName().equals(fileName)) {
                                            fileExists = true;
                                            break;
                                        }
                                    }
                                    
                                    if (!fileExists) {
                                        logger.info("文件不存在，已跳过: {}", filePath);
                                        com.yungotec.LogManager.getInstance().warning("跳过: {} (原因: 文件不存在)", filePath);
                                        if (progressCallback != null) {
                                            progressCallback.onFileSkipped(filePath, "文件不存在");
                                        }
                                        // 切换回初始目录
                                        ftpClient.changeWorkingDirectory(initialDir);
                                        continue;
                                    }
                                } catch (IOException e) {
                                    logger.warn("检查文件存在性失败: {}", e.getMessage());
                                }
                            }
                            
                            // 使用相对路径删除文件
                            boolean success = ftpClient.deleteFile(fileName);
                            
                            // 立即获取删除操作的响应信息（在切换目录之前）
                            String replyString = ftpClient.getReplyString();
                            int replyCode = ftpClient.getReplyCode();
                            
                            // 切换回初始目录
                            ftpClient.changeWorkingDirectory(initialDir);
                            
                            if (success) {
                                logger.info("删除文件成功: {}", filePath);
                                if (progressCallback != null) {
                                    progressCallback.onFileDeleted(filePath);
                                }
                            } else {
                                allSuccess = false;
                                String errorDetail = String.format("删除文件失败: %s, FTP响应码: %d, 响应信息: %s", 
                                    filePath, replyCode, replyString.trim());
                                logger.error(errorDetail);
                                if (progressCallback != null) {
                                    progressCallback.onError(filePath, errorDetail);
                                }
                            }
                        } else {
                            // 如果无法切换目录
                            logger.info("无法切换到目录: {}，文件可能不存在", directory);
                            
                            // 如果启用了skipNonExistent，跳过
                            if (config.deletionTargets.skipNonExistent) {
                                com.yungotec.LogManager.getInstance().warning("跳过: {} (原因: 父目录不存在)", filePath);
                                if (progressCallback != null) {
                                    progressCallback.onFileSkipped(filePath, "父目录不存在");
                                }
                                continue;
                            }
                            
                            // 否则尝试直接删除
                            boolean success = ftpClient.deleteFile(filePath);
                            if (success) {
                                logger.info("删除文件成功: {}", filePath);
                                if (progressCallback != null) {
                                    progressCallback.onFileDeleted(filePath);
                                }
                            } else {
                                allSuccess = false;
                                // 获取FTP服务器返回的详细信息
                                String replyString = ftpClient.getReplyString();
                                int replyCode = ftpClient.getReplyCode();
                                
                                String errorDetail = String.format("删除文件失败: %s, FTP响应码: %d, 响应信息: %s", 
                                    filePath, replyCode, replyString.trim());
                                logger.error(errorDetail);
                                
                                // 推送详细错误信息到UI
                                if (progressCallback != null) {
                                    progressCallback.onError(filePath, errorDetail);
                                }
                            }
                        }
                    } catch (Exception e) {
                        allSuccess = false;
                        String errorMsg = String.format("删除文件异常: %s, 错误: %s", filePath, e.getMessage());
                        logger.error(errorMsg, e);
                        if (progressCallback != null) {
                            progressCallback.onError(filePath, errorMsg);
                        }
                    }
                }
                
                taskConnectionManager.disconnect();
                
                if (progressCallback != null) {
                    progressCallback.onTaskCompleted("删除指定文件", allSuccess);
                }
                
            } catch (Exception e) {
                logger.error("删除指定文件任务失败", e);
                if (progressCallback != null) {
                    progressCallback.onError("删除指定文件", e.getMessage());
                }
            } finally {
                completedTasks.incrementAndGet();
            }
        }
    }
    
    /**
     * 任务监控线程
     */
    private class TaskMonitor implements Runnable {
        @Override
        public void run() {
            try {
                // 等待所有任务完成
                for (Future<?> task : runningTasks) {
                    try {
                        task.get();
                    } catch (CancellationException e) {
                        logger.info("任务被取消");
                    } catch (ExecutionException e) {
                        logger.error("任务执行异常", e.getCause());
                    }
                }
                
                // 检查是否连接失败
                if (connectionFailed.get()) {
                    logger.info("检测到连接失败，任务监控结束");
                    return;
                }
                
                // 检查是否所有任务都已完成
                if (completedTasks.get() >= totalTasks.get()) {
                    synchronized (lock) {
                        isRunning.set(false);
                        if (progressCallback != null) {
                            progressCallback.onAllTasksCompleted();
                        }
                    }
                }
                
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                logger.info("任务监控被中断");
            }
        }
    }
}
