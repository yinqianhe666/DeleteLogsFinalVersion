package com.yungotec;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

/** 在同一个后台线程和 FTP 控制会话中，依次执行一批删除任务。 */
public class DeletionTaskManager {
    private static final Logger logger = LogManager.getLogger(DeletionTaskManager.class);
    private final FtpConnectionManager connectionManager;
    private final ExecutorService executorService;
    private final AtomicBoolean isRunning = new AtomicBoolean();
    private final AtomicBoolean shutdownRequested = new AtomicBoolean();
    private final AtomicInteger completedTasks = new AtomicInteger();
    private final AtomicInteger totalTasks = new AtomicInteger();
    private final Object lock = new Object();
    private ConfigManager.AppConfig config;
    private volatile ProgressCallback progressCallback;
    private volatile FtpFileDeleter activeDeleter;
    private volatile Thread workerThread;
    private volatile BatchResult lastResult;

    public interface ProgressCallback {
        void onTaskStarted(String taskName);
        void onTaskCompleted(String taskName, boolean success);
        void onFileDeleted(String filePath);
        void onDirectoryDeleted(String dirPath);
        void onFileSkipped(String path, String reason);
        void onError(String taskName, String error);
        void onProgressUpdate(int completed, int total, long filesDeleted, long dirsDeleted);
        void onAllTasksCompleted();
        void onConnectionLost();
        default void onBatchCompleted(BatchResult result) { onAllTasksCompleted(); }
    }

    /** completedTasks 包含成功和失败的已结束任务；未执行任务单独计数。 */
    public static final class BatchResult {
        private final int totalTasks;
        private final int completedTasks;
        private final int failedTasks;
        private final long filesDeleted;
        private final long dirsDeleted;
        private final Map<String, String> failures;
        private final boolean connectionFailed;
        private final boolean cancelled;

        private BatchResult(int totalTasks, int completedTasks, int failedTasks,
                            long filesDeleted, long dirsDeleted, Map<String, String> failures,
                            boolean connectionFailed, boolean cancelled) {
            this.totalTasks = totalTasks;
            this.completedTasks = completedTasks;
            this.failedTasks = failedTasks;
            this.filesDeleted = filesDeleted;
            this.dirsDeleted = dirsDeleted;
            this.failures = Collections.unmodifiableMap(new LinkedHashMap<>(failures));
            this.connectionFailed = connectionFailed;
            this.cancelled = cancelled;
        }
        public int getTotalTasks() { return totalTasks; }
        public int getCompletedTasks() { return completedTasks; }
        public int getFailedTasks() { return failedTasks; }
        public int getUncompletedTasks() { return totalTasks - completedTasks; }
        public long getFilesDeleted() { return filesDeleted; }
        public long getDirsDeleted() { return dirsDeleted; }
        public Map<String, String> getFailures() { return failures; }
        public boolean isConnectionFailed() { return connectionFailed; }
        public boolean isCancelled() { return cancelled; }
        public boolean isSuccess() {
            return !cancelled && !connectionFailed && failedTasks == 0
                    && getUncompletedTasks() == 0 && failures.isEmpty();
        }
    }

    public DeletionTaskManager(FtpConnectionManager connectionManager) {
        this.connectionManager = connectionManager;
        this.executorService = Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "DeletionTask");
            thread.setDaemon(true);
            return thread;
        });
    }

    public void setProgressCallback(ProgressCallback callback) { progressCallback = callback; }

    public void setConfig(ConfigManager.AppConfig config) {
        synchronized (lock) {
            if (isRunning.get()) {
                throw new IllegalStateException("删除任务正在执行，不能更换批次配置");
            }
            this.config = config;
        }
    }

    /** 只提交批次；连接、遍历、删除和断开均由后台工作线程处理。 */
    public boolean startDeletion() {
        synchronized (lock) {
            if (isRunning.get() || shutdownRequested.get() || config == null
                    || config.ftpConnection == null || config.deletionTargets == null) {
                return false;
            }
            int taskCount = config.deletionTargets.clearDirectories.size()
                    + (config.deletionTargets.deleteFiles.isEmpty() ? 0 : 1);
            if (taskCount == 0) { return false; }
            ConfigManager.AppConfig batchConfig = config;
            ProgressCallback callback = progressCallback;
            completedTasks.set(0);
            totalTasks.set(taskCount);
            lastResult = null;
            isRunning.set(true);
            try {
                executorService.execute(() -> runBatch(batchConfig, callback));
                return true;
            } catch (RejectedExecutionException e) {
                isRunning.set(false);
                return false;
            }
        }
    }

    private void runBatch(ConfigManager.AppConfig batchConfig, ProgressCallback callback) {
        workerThread = Thread.currentThread();
        FtpFileDeleter deleter = null;
        Map<String, String> failures = new LinkedHashMap<>();
        Set<String> unfinishedTargets = configuredTargets(batchConfig);
        Set<String> unverifiedTargets = new LinkedHashSet<>(unfinishedTargets);
        int failedTasks = 0;
        boolean connectionFailed = false;
        try {
            if (shouldStop()) { return; }
            ConfigManager.AppConfig.FtpConfig ftp = batchConfig.ftpConnection;
            connectionManager.updateConfig(ftp.host, ftp.port, ftp.username, ftp.password,
                    ftp.connectTimeout * 1000, ftp.dataTimeout * 1000,
                    ftp.retryAttempts, ftp.retryDelay * 1000);
            if (!connectionManager.connect()) {
                connectionFailed = !shouldStop();
                String reason = shouldStop() ? "批次已取消" : connectionManager.getLastError();
                if (reason == null || reason.isBlank()) { reason = "无法连接FTP服务器"; }
                failures.put("FTP连接", reason);
                if (callback != null) { callback.onError("FTP连接", reason); }
                if (connectionFailed && callback != null) { callback.onConnectionLost(); }
                return;
            }
            deleter = new FtpFileDeleter(connectionManager, batchConfig.deletionTargets.skipNonExistent);
            activeDeleter = deleter;
            installDeletionCallback(deleter, callback, unfinishedTargets);
            FtpFileDeleter batchDeleter = deleter;
            List<DeletionTask> tasks = new ArrayList<>();
            for (ConfigManager.AppConfig.DirectoryConfig dir : batchConfig.deletionTargets.clearDirectories) {
                tasks.add(new DeletionTask("清空目录: " + dir.path, Collections.singletonList(targetPath(dir.path)),
                        () -> batchDeleter.clearDirectory(dir.path, dir.keepStructure)));
            }
            if (!batchConfig.deletionTargets.deleteFiles.isEmpty()) {
                List<String> files = new ArrayList<>(batchConfig.deletionTargets.deleteFiles);
                List<String> targets = new ArrayList<>();
                for (String path : files) { targets.add(targetPath(path)); }
                tasks.add(new DeletionTask("删除指定文件 (" + files.size() + "个)", targets,
                        () -> batchDeleter.deleteSpecifiedFiles(files)));
            }
            // 旧代码中的 DeleteLogFilesTask 未被调度，不能在此新增隐式删除范围。
            for (DeletionTask task : tasks) {
                if (shouldStop()) { break; }
                if (callback != null) { callback.onTaskStarted(task.name); }
                boolean success;
                try {
                    success = task.action.getAsBoolean();
                } catch (Exception e) {
                    success = false;
                    String reason = errorMessage(e);
                    failures.put(task.name, reason);
                    logger.error("删除任务失败: {}", task.name, e);
                    if (callback != null) { callback.onError(task.name, reason); }
                }
                if (!success) {
                    failedTasks++;
                    failures.putIfAbsent(task.name, shouldStop() ? "任务已取消" : "任务未全部完成，请查看失败详情");
                } else {
                    unfinishedTargets.removeAll(task.targets);
                    unverifiedTargets.removeAll(task.targets);
                }
                completedTasks.incrementAndGet();
                if (callback != null) {
                    callback.onTaskCompleted(task.name, success);
                    callback.onProgressUpdate(completedTasks.get(), totalTasks.get(),
                            deleter.getDeletedFilesCount(), deleter.getDeletedDirsCount());
                }
                if (deleter.hasConnectionFailure()) {
                    connectionFailed = true;
                    if (callback != null) { callback.onConnectionLost(); }
                    break;
                }
            }
        } catch (Exception e) {
            failures.put("删除批次", errorMessage(e));
            logger.error("执行删除批次失败", e);
            if (callback != null) { callback.onError("删除批次", errorMessage(e)); }
        } finally {
            try {
                connectionManager.disconnect();
            } catch (Exception e) {
                failures.put("断开FTP连接", errorMessage(e));
                logger.warn("释放FTP连接失败", e);
            }
            long filesDeleted = 0;
            long dirsDeleted = 0;
            if (deleter != null) {
                filesDeleted = deleter.getDeletedFilesCount();
                dirsDeleted = deleter.getDeletedDirsCount();
                failures.putAll(deleter.getFailures());
                connectionFailed |= deleter.hasConnectionFailure();
            }
            if (connectionFailed || shouldStop()) {
                // DELE 已确认也可能随后重新生成；中断批次不能声称已完成最终核验。
                unfinishedTargets.addAll(unverifiedTargets);
            }
            String unfinishedReason = shouldStop() ? "删除已取消，目标未完成最终核验"
                    : connectionFailed ? "FTP通信失败，目标未完成最终核验" : "目标未完成最终核验";
            for (String path : unfinishedTargets) {
                if (failures.putIfAbsent(path, unfinishedReason) == null) {
                    logger.error("未完成: {}: {}", path, unfinishedReason);
                    if (callback != null) { callback.onError(path, unfinishedReason); }
                }
            }
            BatchResult result = new BatchResult(totalTasks.get(), completedTasks.get(), failedTasks,
                    filesDeleted, dirsDeleted, failures, connectionFailed, shouldStop());
            synchronized (lock) {
                lastResult = result;
                activeDeleter = null;
                workerThread = null;
                isRunning.set(false);
            }
            if (callback != null) {
                callback.onProgressUpdate(result.getCompletedTasks(), result.getTotalTasks(), filesDeleted, dirsDeleted);
                callback.onBatchCompleted(result);
            }
        }
    }

    private void installDeletionCallback(FtpFileDeleter deleter, ProgressCallback callback,
                                         Set<String> unfinishedTargets) {
        deleter.setProgressCallback(new FtpFileDeleter.DeletionProgressCallback() {
            @Override
            public void onFileDeleted(String path) {
                unfinishedTargets.remove(targetPath(path));
                if (callback != null) { callback.onFileDeleted(path); }
            }
            @Override
            public void onDirectoryDeleted(String path) {
                unfinishedTargets.remove(targetPath(path));
                if (callback != null) { callback.onDirectoryDeleted(path); }
            }
            @Override
            public void onFileSkipped(String path, String reason) {
                unfinishedTargets.remove(targetPath(path));
                if (callback != null) { callback.onFileSkipped(path, reason); }
            }
            @Override
            public void onError(String path, String error) {
                if (callback != null) { callback.onError(path, error); }
            }
            @Override
            public void onProgressUpdate(long files, long dirs) {
                if (callback != null) {
                    callback.onProgressUpdate(completedTasks.get(), totalTasks.get(), files, dirs);
                }
            }
        });
    }

    private static Set<String> configuredTargets(ConfigManager.AppConfig batchConfig) {
        Set<String> paths = new LinkedHashSet<>();
        for (ConfigManager.AppConfig.DirectoryConfig dir : batchConfig.deletionTargets.clearDirectories) {
            paths.add(targetPath(dir.path));
        }
        for (String path : batchConfig.deletionTargets.deleteFiles) { paths.add(targetPath(path)); }
        return paths;
    }

    private static String targetPath(String path) {
        String result = path.startsWith("/") ? path : "/" + path;
        while (result.length() > 1 && result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }

    private boolean shouldStop() {
        return shutdownRequested.get() || Thread.currentThread().isInterrupted();
    }

    private static String errorMessage(Exception e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }

    public boolean isRunning() { return isRunning.get(); }
    public BatchResult getLastResult() { return lastResult; }
    public int getProgress() {
        int total = totalTasks.get();
        return total == 0 ? 0 : completedTasks.get() * 100 / total;
    }

    /** 非阻塞地请求停止；连接由工作线程在 finally 中释放。 */
    public void shutdown() {
        synchronized (lock) {
            shutdownRequested.set(true);
            FtpFileDeleter deleter = activeDeleter;
            if (deleter != null) { deleter.stop(); }
            Thread worker = workerThread;
            if (worker != null) { worker.interrupt(); }
            executorService.shutdown();
        }
    }

    public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
        return executorService.awaitTermination(timeout, unit);
    }

    private static final class DeletionTask {
        private final String name;
        private final List<String> targets;
        private final BooleanSupplier action;
        private DeletionTask(String name, List<String> targets, BooleanSupplier action) {
            this.name = name;
            this.targets = targets;
            this.action = action;
        }
    }
}
