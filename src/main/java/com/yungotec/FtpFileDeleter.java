package com.yungotec;

import org.apache.commons.net.MalformedServerReplyException;
import org.apache.commons.net.ftp.FTPClient;
import org.apache.commons.net.ftp.FTPFile;
import org.apache.commons.net.ftp.FTPListParseEngine;
import org.apache.commons.net.ftp.FTPReply;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/** A single worker owns this deleter and its control session for the whole batch. */
public class FtpFileDeleter {
    private static final Logger logger = LogManager.getLogger(FtpFileDeleter.class);
    private final FtpConnectionManager manager;
    private final FTPClient originalClient;
    private final boolean skipNonExistent;
    private final AtomicBoolean stopped = new AtomicBoolean();
    private final AtomicLong deletedFiles = new AtomicLong();
    private final AtomicLong deletedDirs = new AtomicLong();
    private final Set<String> confirmedFiles = new LinkedHashSet<>();
    private final Set<String> confirmedDirs = new LinkedHashSet<>();
    private final Set<String> countedFiles = new LinkedHashSet<>();
    private final Set<String> countedDirs = new LinkedHashSet<>();
    private final Map<String, String> failures = Collections.synchronizedMap(new LinkedHashMap<>());
    private volatile boolean connectionFailure;
    private DeletionProgressCallback callback;

    public interface DeletionProgressCallback {
        void onFileDeleted(String filePath);
        void onDirectoryDeleted(String dirPath);
        void onError(String path, String error);
        void onProgressUpdate(long filesDeleted, long dirsDeleted);
        default void onFileSkipped(String path, String reason) { }
    }

    public FtpFileDeleter(FtpConnectionManager manager, boolean skipNonExistent) {
        this.manager = manager;
        this.originalClient = null;
        this.skipNonExistent = skipNonExistent;
    }

    public FtpFileDeleter(FTPClient ftpClient) {
        this.manager = null;
        this.originalClient = ftpClient;
        this.skipNonExistent = true;
    }

    public void setProgressCallback(DeletionProgressCallback callback) { this.callback = callback; }
    public void stop() { stopped.set(true); }
    public void reset() {
        stopped.set(false);
        deletedFiles.set(0);
        deletedDirs.set(0);
        confirmedFiles.clear();
        confirmedDirs.clear();
        countedFiles.clear();
        countedDirs.clear();
        failures.clear();
        connectionFailure = false;
    }

    /** true keeps all directories; false removes children and the target itself. */
    public boolean clearDirectory(String dirPath, boolean keepStructure) {
        String root = absolute(dirPath);
        logger.info("开始清空目录: {}, 保留结构: {}", root, keepStructure);
        try {
            for (int pass = 0; pass < attempts(); pass++) {
                Snapshot snapshot = scan(root, true, false);
                if (snapshot.missing) {
                    if (confirmedDirs.contains(root) || skipNonExistent) { return !hasFailureUnder(root); }
                    return fail(root, "目标目录不存在");
                }
                deleteSnapshot(snapshot, !keepStructure);
                if (connectionFailure) { return false; }
                Snapshot remaining = scan(root, true, false);
                if (remaining.missing || (keepStructure && remaining.files.isEmpty())) {
                    return !hasFailureUnder(root);
                }
                if (pass + 1 == attempts()) { recordResidual(remaining, !keepStructure); return false; }
                allowObservedResidual(snapshotPaths(remaining));
                supplementalPause(root, pass + 1);
            }
        } catch (IOException e) { return fail(root, e.getMessage()); }
        return false;
    }

    /** Retains the existing nonrecursive, case-insensitive log-prefix rule. */
    public boolean deleteLogFiles(String dirPath) {
        String root = absolute(dirPath);
        try {
            for (int pass = 0; pass < attempts(); pass++) {
                Snapshot snapshot = scan(root, false, true);
                if (snapshot.missing) { return skipNonExistent || fail(root, "目标目录不存在"); }
                deleteSnapshot(snapshot, false);
                if (connectionFailure) { return false; }
                Snapshot remaining = scan(root, false, true);
                if (remaining.missing || remaining.files.isEmpty()) { return !hasFailureUnder(root); }
                if (pass + 1 == attempts()) { recordResidual(remaining, false); return false; }
                allowObservedResidual(snapshotPaths(remaining));
                supplementalPause(root, pass + 1);
            }
        } catch (IOException e) { return fail(root, e.getMessage()); }
        return false;
    }

    /** Group exact configured names by parent; do not expand FTP wildcard patterns. */
    public boolean deleteSpecifiedFiles(List<String> filePaths) {
        Map<String, Set<String>> groups = new LinkedHashMap<>();
        for (String path : filePaths) {
            String fullPath = absolute(path);
            groups.computeIfAbsent(parent(fullPath), ignored -> new LinkedHashSet<>()).add(fullPath);
        }
        boolean success = true;
        for (Map.Entry<String, Set<String>> group : groups.entrySet()) {
            try {
                Set<String> present = names(listDirectory(group.getKey()));
                Set<String> pending = new LinkedHashSet<>();
                for (String path : group.getValue()) {
                    if (confirmedFiles.contains(path)) { continue; }
                    if (present.contains(name(path))) { pending.add(path); }
                    else if (skipNonExistent) { skipped(path); }
                    else { success = fail(path, "指定文件不存在"); }
                }
                for (int pass = 0; pass < attempts(); pass++) {
                    for (String path : pending) {
                        checkStopped();
                        if (!failures.containsKey(path) && !confirmedFiles.contains(path)) {
                            success = deleteEntry(path, false) && success;
                        }
                        if (connectionFailure) { return false; }
                    }
                    Set<String> remaining = names(listDirectory(group.getKey()));
                    pending.clear();
                    for (String path : group.getValue()) {
                        if (remaining.contains(name(path))) { pending.add(path); }
                    }
                    if (pending.isEmpty()) { break; }
                    if (pass + 1 == attempts()) {
                        for (String path : pending) { fail(path, "结束核验仍有目标文件，已达到有限补充删除上限"); }
                        success = false;
                    } else {
                        allowObservedResidual(pending);
                        supplementalPause(group.getKey(), pass + 1);
                    }
                }
            } catch (MissingPathException e) {
                for (String path : group.getValue()) {
                    if (confirmedFiles.contains(path)) { continue; }
                    if (skipNonExistent) { skipped(path); }
                    else { success = fail(path, "父目录不存在"); }
                }
            } catch (IOException e) {
                for (String path : group.getValue()) {
                    if (!confirmedFiles.contains(path)) { fail(path, e.getMessage()); }
                }
                success = false;
            }
            if (connectionFailure) { return false; }
        }
        return success;
    }

    private Snapshot scan(String path, boolean recursive, boolean logOnly) throws IOException {
        Snapshot result = new Snapshot();
        scanInto(path, recursive, logOnly, result, true);
        return result;
    }

    private void scanInto(String path, boolean recursive, boolean logOnly, Snapshot result, boolean root) throws IOException {
        checkStopped();
        FTPFile[] entries;
        try { entries = listDirectory(path); }
        catch (MissingPathException e) { if (root) { result.missing = true; } return; }
        result.directories.add(path);
        for (FTPFile entry : entries) {
            String entryName = entry.getName();
            if (".".equals(entryName) || "..".equals(entryName)) { continue; }
            String child = ("/".equals(path) ? "" : path) + "/" + entryName;
            if (entry.isDirectory()) {
                if (recursive) { scanInto(child, true, logOnly, result, false); }
            } else if (!logOnly || (entry.isFile() && entryName.toLowerCase(Locale.ROOT).startsWith("log"))) {
                result.files.add(child);
            }
        }
    }

    private void deleteSnapshot(Snapshot snapshot, boolean removeDirectories) throws IOException {
        for (String file : snapshot.files) {
            checkStopped();
            if (!confirmedFiles.contains(file) && !failures.containsKey(file)) { deleteEntry(file, false); }
            if (connectionFailure) { return; }
        }
        if (removeDirectories) {
            for (int i = snapshot.directories.size() - 1; i >= 0; i--) {
                String dir = snapshot.directories.get(i);
                if (!confirmedDirs.contains(dir) && !hasFailureUnder(dir)) { deleteEntry(dir, true); }
                if (connectionFailure) { return; }
            }
        }
    }

    /** After a lost DELE/RMD acknowledgement, re-list before issuing the mutation again. */
    private boolean deleteEntry(String path, boolean directory) throws IOException {
        boolean uncertain = false;
        for (int attempt = 1; attempt <= attempts(); attempt++) {
            checkStopped();
            try {
                if (uncertain && findEntry(path) == null) { confirmed(path, directory); return true; }
                boolean deleted;
                try { deleted = directory ? client().removeDirectory(path) : client().deleteFile(path); }
                catch (IOException e) { uncertain = true; throw e; }
                if (deleted) { confirmed(path, directory); return true; }
                ReplyFailure failure = replyFailure("删除失败");
                if (failure.code == 550) {
                    FTPFile existing = findEntry(path);
                    if (existing == null && skipNonExistent) { skipped(path); return true; }
                    // A newly generated child may make RMD fail. Defer to the bounded next sweep.
                    if (directory && existing != null && listDirectory(path).length > 0) { return false; }
                }
                throw failure;
            } catch (IOException e) {
                try { if (!recover(e, path, attempt)) { return fail(path, e.getMessage()); } }
                catch (IOException recoveryError) { return fail(path, recoveryError.getMessage()); }
            }
        }
        return false;
    }

    /** Absolute LIST avoids per-file PWD/CWD/NOOP without skipping verification. */
    private FTPFile[] listDirectory(String path) throws IOException {
        for (int attempt = 1; attempt <= attempts(); attempt++) {
            checkStopped();
            try {
                FTPListParseEngine engine = client().initiateListParsing(path);
                if (FTPReply.isPositiveCompletion(client().getReplyCode())) {
                    List<FTPFile> entries = new ArrayList<>();
                    while (engine.hasNext()) {
                        FTPFile[] parsed = engine.getNext(1);
                        if (parsed.length != 1 || parsed[0] == null || !parsed[0].isValid()
                                || parsed[0].getName() == null || parsed[0].getName().isEmpty()) {
                            throw new MalformedServerReplyException("目录列表含无法解析的项目，不能确认目录为空: " + path);
                        }
                        entries.add(parsed[0]);
                    }
                    return entries.toArray(FTPFile[]::new);
                }
                ReplyFailure failure = replyFailure("读取目录失败: " + path);
                if (failure.code == 550 && !"/".equals(path)) {
                    // 550 can mean permission denied. Only a successful parent LIST proves absence.
                    if (!names(listDirectory(parent(path))).contains(name(path))) { throw new MissingPathException(path); }
                }
                throw failure;
            } catch (MissingPathException e) { throw e; }
            catch (IOException e) { if (!recover(e, path, attempt)) { throw e; } }
        }
        throw new IOException("读取目录重试次数已用尽: " + path);
    }

    private FTPFile findEntry(String path) throws IOException {
        if ("/".equals(path)) { FTPFile root = new FTPFile(); root.setType(FTPFile.DIRECTORY_TYPE); return root; }
        try {
            for (FTPFile entry : listDirectory(parent(path))) {
                if (name(path).equals(entry.getName())) { return entry; }
            }
            return null;
        } catch (MissingPathException e) { return null; }
    }

    private boolean recover(IOException error, String path, int attempt) throws IOException {
        if (stopped.get() || Thread.currentThread().isInterrupted()) { throw new InterruptedIOException("删除操作已停止"); }
        boolean recoverable = error instanceof ReplyFailure ? ((ReplyFailure) error).recoverable()
            : manager != null && manager.isRecoverable(error);
        if (!recoverable) {
            if (error instanceof MalformedServerReplyException) { connectionFailure = true; abort(); }
            return false;
        }
        // Do not send QUIT on, or reuse, a desynchronized control stream.
        abort();
        if (attempt >= attempts() || manager == null) { connectionFailure = true; return false; }
        logger.warn("通信异常，保留任务并重连 ({}/{}): {}: {}", attempt, attempts(), path, error.getMessage());
        com.yungotec.LogManager.getInstance().warning("通信异常，保留任务并重连 (%d/%d): %s: %s",
            attempt, attempts(), path, error.getMessage());
        pause();
        checkStopped();
        if (!manager.reconnect()) {
            connectionFailure = true;
            throw new IOException("FTP重连失败，未完成任务: " + path + "; " + manager.getLastError(), error);
        }
        return true;
    }

    private FTPClient client() { return manager == null ? originalClient : manager.getFtpClient(); }
    private int attempts() { return manager == null ? 1 : Math.max(1, manager.getMaxRetryAttempts()); }
    private void abort() { if (manager != null) { manager.abortConnection(); } }
    private void pause() throws InterruptedIOException {
        try { if (manager != null) { Thread.sleep(Math.max(0, manager.getRetryDelay())); } }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new InterruptedIOException("删除操作已停止"); }
    }
    private void supplementalPause(String path, int pass) throws IOException {
        com.yungotec.LogManager.getInstance().warning("核验发现残留，进行有限补充删除 (%d/%d): %s", pass, attempts() - 1, path);
        pause();
    }
    private void checkStopped() throws InterruptedIOException {
        if (stopped.get() || Thread.currentThread().isInterrupted()) { throw new InterruptedIOException("删除操作已停止"); }
    }
    private void confirmed(String path, boolean directory) {
        Set<String> confirmed = directory ? confirmedDirs : confirmedFiles;
        confirmed.add(path);
        // Re-listing may observe a newly generated file at an acknowledged path.
        // A bounded supplemental pass can remove it, but never count the same path twice.
        if (!(directory ? countedDirs : countedFiles).add(path)) { return; }
        if (directory) { deletedDirs.incrementAndGet(); } else { deletedFiles.incrementAndGet(); }
        logger.info("已确认删除{}: {}", directory ? "目录" : "文件", path);
        if (callback != null) {
            if (directory) { callback.onDirectoryDeleted(path); } else { callback.onFileDeleted(path); }
            callback.onProgressUpdate(deletedFiles.get(), deletedDirs.get());
        }
    }
    private void skipped(String path) {
        com.yungotec.LogManager.getInstance().warning("跳过: %s (原因: 文件或目录不存在)", path);
        if (callback != null) { callback.onFileSkipped(path, "文件或目录不存在"); }
    }
    private List<String> snapshotPaths(Snapshot snapshot) {
        List<String> paths = new ArrayList<>(snapshot.files);
        paths.addAll(snapshot.directories);
        return paths;
    }
    private void allowObservedResidual(Collection<String> observedPaths) {
        // Only a fresh successful directory listing can authorize a repeated path.
        confirmedFiles.removeAll(observedPaths);
        confirmedDirs.removeAll(observedPaths);
    }
    private boolean fail(String path, String reason) {
        String detail = reason == null ? "未知FTP错误" : reason.trim();
        if (failures.putIfAbsent(path, detail) == null) {
            logger.error("未完成: {}: {}", path, detail);
            if (callback != null) { callback.onError(path, detail); }
        }
        return false;
    }
    private boolean hasFailureUnder(String path) {
        synchronized (failures) {
            for (String failed : failures.keySet()) {
                if (failed.equals(path) || failed.startsWith(path + "/")) { return true; }
            }
        }
        return false;
    }
    private void recordResidual(Snapshot remaining, boolean directories) {
        for (String file : remaining.files) { fail(file, "结束核验仍有目标文件，已达到有限补充删除上限（可能正在持续生成）"); }
        if (directories) {
            for (String dir : remaining.directories) { fail(dir, "结束核验目录未删除，已达到有限补充删除上限"); }
        }
    }
    private ReplyFailure replyFailure(String operation) {
        return new ReplyFailure(client().getReplyCode(), operation + ", FTP响应码: " + client().getReplyCode()
            + ", " + client().getReplyString().trim());
    }
    private static Set<String> names(FTPFile[] entries) {
        Set<String> result = new LinkedHashSet<>();
        for (FTPFile entry : entries) { result.add(entry.getName()); }
        return result;
    }
    private static String absolute(String path) {
        String result = path.startsWith("/") ? path : "/" + path;
        while (result.length() > 1 && result.endsWith("/")) { result = result.substring(0, result.length() - 1); }
        return result;
    }
    private static String parent(String path) { int slash = path.lastIndexOf('/'); return slash <= 0 ? "/" : path.substring(0, slash); }
    private static String name(String path) { return path.substring(path.lastIndexOf('/') + 1); }
    private static final class Snapshot {
        private boolean missing;
        private final List<String> files = new ArrayList<>();
        private final List<String> directories = new ArrayList<>();
    }
    private static final class MissingPathException extends IOException {
        MissingPathException(String path) { super("文件或目录不存在: " + path); }
    }
    private static final class ReplyFailure extends IOException {
        private final int code;
        ReplyFailure(int code, String message) { super(message); this.code = code; }
        boolean recoverable() { return code >= 400 && code < 500; }
    }
    public Map<String, String> getFailures() { synchronized (failures) { return new LinkedHashMap<>(failures); } }
    public boolean hasConnectionFailure() { return connectionFailure; }
    public String getDeletionStats() { return String.format("已删除 %d 个文件，%d 个目录", getDeletedFilesCount(), getDeletedDirsCount()); }
    public long getDeletedFilesCount() { return deletedFiles.get(); }
    public long getDeletedDirsCount() { return deletedDirs.get(); }
}
