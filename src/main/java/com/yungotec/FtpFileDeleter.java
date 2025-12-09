package com.yungotec;

import org.apache.commons.net.ftp.FTPClient;
import org.apache.commons.net.ftp.FTPFile;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * FTP文件删除器
 * 负责递归删除FTP服务器上的文件和目录
 */
public class FtpFileDeleter {
    private static final Logger logger = LogManager.getLogger(FtpFileDeleter.class);
    
    private FTPClient ftpClient;
    private AtomicBoolean isStopped;
    private AtomicLong deletedFilesCount;
    private AtomicLong deletedDirsCount;
    private DeletionProgressCallback progressCallback;
    
    public interface DeletionProgressCallback {
        void onFileDeleted(String filePath);
        void onDirectoryDeleted(String dirPath);
        void onError(String path, String error);
        void onProgressUpdate(long filesDeleted, long dirsDeleted);
    }
    
    public FtpFileDeleter(FTPClient ftpClient) {
        this.ftpClient = ftpClient;
        this.isStopped = new AtomicBoolean(false);
        this.deletedFilesCount = new AtomicLong(0);
        this.deletedDirsCount = new AtomicLong(0);
    }
    
    /**
     * 设置进度回调
     * @param callback 进度回调接口
     */
    public void setProgressCallback(DeletionProgressCallback callback) {
        this.progressCallback = callback;
    }
    
    /**
     * 停止删除操作
     */
    public void stop() {
        isStopped.set(true);
        logger.info("收到停止删除信号");
    }
    
    /**
     * 重置停止状态
     */
    public void reset() {
        isStopped.set(false);
        deletedFilesCount.set(0);
        deletedDirsCount.set(0);
    }
    
    /**
     * 处理目录删除操作
     * @param dirPath 目录路径
     * @param keepStructure 是否保留目录结构
     *                      true = 只删除文件，保留所有目录结构
     *                      false = 删除所有内容并删除目录本身
     * @return 是否成功
     */
    public boolean clearDirectory(String dirPath, boolean keepStructure) {
        if (isStopped.get()) {
            return false;
        }
        
        logger.info("开始清空目录: {}, 保留结构: {}", dirPath, keepStructure);
        
        try {
            // 保存当前工作目录
            String currentDir = ftpClient.printWorkingDirectory();
            
            // 确保使用绝对路径
            String absolutePath = dirPath.startsWith("/") ? dirPath : "/" + dirPath;
            if (!ftpClient.changeWorkingDirectory(absolutePath)) {
                logger.warn("无法进入目录: {} (回复代码: {}, 回复信息: {})", 
                           absolutePath, ftpClient.getReplyCode(), ftpClient.getReplyString());
                return true; // 目录不存在或无法访问，跳过
            }
            
            // 获取目录内容
            FTPFile[] files = ftpClient.listFiles();
            if (files == null || files.length == 0) {
                logger.info("目录为空: {}", dirPath);
                // 返回原始目录
                ftpClient.changeWorkingDirectory(currentDir);
                
                // 如果不保留目录结构，即使目录为空也要删除它
                if (!keepStructure) {
                    try {
                        boolean dirDeleted = ftpClient.removeDirectory(absolutePath);
                        if (dirDeleted) {
                            logger.info("删除空目录成功: {}", dirPath);
                            deletedDirsCount.incrementAndGet();
                            if (progressCallback != null) {
                                progressCallback.onDirectoryDeleted(dirPath);
                            }
                        } else {
                            logger.warn("删除空目录失败: {}, FTP响应: {}", 
                                       dirPath, ftpClient.getReplyString());
                        }
                    } catch (IOException e) {
                        logger.error("删除空目录时出错: {}", dirPath, e);
                    }
                }
                return true;
            }
            
            // 根据keepStructure决定是否删除子目录
            for (FTPFile file : files) {
                if (isStopped.get()) {
                    logger.info("删除操作被停止");
                    return false;
                }
                
                String fileName = file.getName();
                if (".".equals(fileName) || "..".equals(fileName)) {
                    continue;
                }
                
                String fullPath = dirPath + "/" + fileName;
                
                if (file.isDirectory()) {
                    if (keepStructure) {
                        // 保留目录结构，递归清空子目录内容
                        clearDirectory(fullPath, keepStructure);
                    } else {
                        // 不保留结构，递归删除整个子目录
                        if (deleteDirectoryRecursive(fullPath)) {
                            deletedDirsCount.incrementAndGet();
                            if (progressCallback != null) {
                                progressCallback.onDirectoryDeleted(fullPath);
                            }
                        }
                    }
                } else {
                    // 删除文件（无论是否保留结构都要删除文件）
                    if (deleteFile(fullPath)) {
                        deletedFilesCount.incrementAndGet();
                        if (progressCallback != null) {
                            progressCallback.onFileDeleted(fullPath);
                        }
                    }
                }
                
                // 更新进度
                if (progressCallback != null) {
                    progressCallback.onProgressUpdate(deletedFilesCount.get(), deletedDirsCount.get());
                }
            }
            
            // 返回原始工作目录
            ftpClient.changeWorkingDirectory(currentDir);
            
            // 如果不保留目录结构，删除目录本身
            if (!keepStructure) {
                try {
                    boolean dirDeleted = ftpClient.removeDirectory(absolutePath);
                    if (dirDeleted) {
                        logger.info("删除目录本身成功: {}", dirPath);
                        deletedDirsCount.incrementAndGet();
                        if (progressCallback != null) {
                            progressCallback.onDirectoryDeleted(dirPath);
                        }
                    } else {
                        logger.warn("删除目录本身失败: {}, FTP响应: {}", 
                                   dirPath, ftpClient.getReplyString());
                    }
                } catch (IOException e) {
                    logger.error("删除目录本身时出错: {}", dirPath, e);
                }
            }
            
            logger.info("目录处理完成: {} (删除了{}个文件，{}个目录，保留结构: {})", 
                       dirPath, deletedFilesCount.get(), deletedDirsCount.get(), keepStructure);
            return true;
            
        } catch (IOException e) {
            logger.error("清空目录失败: {}", dirPath, e);
            if (progressCallback != null) {
                progressCallback.onError(dirPath, e.getMessage());
            }
            return false;
        }
    }
    
    /**
     * 删除指定目录下的log开头文件
     * @param dirPath 目录路径
     * @return 是否成功
     */
    public boolean deleteLogFiles(String dirPath) {
        if (isStopped.get()) {
            return false;
        }
        
        logger.info("开始删除log开头文件: {}", dirPath);
        
        try {
            // 确保使用绝对路径
            String absolutePath = dirPath.startsWith("/") ? dirPath : "/" + dirPath;
            if (!ftpClient.changeWorkingDirectory(absolutePath)) {
                logger.warn("无法进入目录: {} (回复代码: {}, 回复信息: {})", 
                           absolutePath, ftpClient.getReplyCode(), ftpClient.getReplyString());
                return true; // 目录不存在或无法访问，跳过
            }
            
            // 获取目录内容
            FTPFile[] files = ftpClient.listFiles();
            if (files == null || files.length == 0) {
                logger.info("目录为空: {}", dirPath);
                return true;
            }
            
            // 删除log开头的文件
            for (FTPFile file : files) {
                if (isStopped.get()) {
                    logger.info("删除操作被停止");
                    return false;
                }
                
                String fileName = file.getName();
                if (".".equals(fileName) || "..".equals(fileName)) {
                    continue;
                }
                
                // 只删除文件，不删除目录
                if (file.isFile() && fileName.toLowerCase().startsWith("log")) {
                    String fullPath = dirPath + "/" + fileName;
                    if (deleteFile(fullPath)) {
                        deletedFilesCount.incrementAndGet();
                        if (progressCallback != null) {
                            progressCallback.onFileDeleted(fullPath);
                        }
                    }
                }
                
                // 更新进度
                if (progressCallback != null) {
                    progressCallback.onProgressUpdate(deletedFilesCount.get(), deletedDirsCount.get());
                }
            }
            
            logger.info("log文件删除完成: {} (删除了{}个文件)", dirPath, deletedFilesCount.get());
            return true;
            
        } catch (IOException e) {
            logger.error("删除log文件失败: {}", dirPath, e);
            if (progressCallback != null) {
                progressCallback.onError(dirPath, e.getMessage());
            }
            return false;
        }
    }
    
    /**
     * 递归删除目录及其所有内容
     * @param dirPath 目录路径
     * @return 是否成功
     */
    private boolean deleteDirectoryRecursive(String dirPath) {
        if (isStopped.get()) {
            return false;
        }
        
        try {
            // 进入目录
            if (!ftpClient.changeWorkingDirectory(dirPath)) {
                logger.warn("无法进入目录: {}", dirPath);
                return false;
            }
            
            // 获取目录内容
            FTPFile[] files = ftpClient.listFiles();
            if (files != null) {
                for (FTPFile file : files) {
                    if (isStopped.get()) {
                        return false;
                    }
                    
                    String fileName = file.getName();
                    if (".".equals(fileName) || "..".equals(fileName)) {
                        continue;
                    }
                    
                    String fullPath = dirPath + "/" + fileName;
                    
                    if (file.isDirectory()) {
                        // 递归删除子目录
                        deleteDirectoryRecursive(fullPath);
                    } else {
                        // 删除文件
                        deleteFile(fullPath);
                    }
                }
            }
            
            // 返回上级目录
            ftpClient.changeToParentDirectory();
            
            // 删除空目录
            return ftpClient.removeDirectory(dirPath);
            
        } catch (IOException e) {
            logger.error("递归删除目录失败: {}", dirPath, e);
            return false;
        }
    }
    
    /**
     * 删除单个文件
     * @param filePath 文件路径
     * @return 是否成功
     */
    private boolean deleteFile(String filePath) {
        try {
            boolean success = ftpClient.deleteFile(filePath);
            if (success) {
                logger.debug("文件删除成功: {}", filePath);
            } else {
                // 获取FTP服务器的详细响应
                String replyString = ftpClient.getReplyString();
                int replyCode = ftpClient.getReplyCode();
                logger.warn("文件删除失败: {}, FTP响应码: {}, 响应信息: {}", 
                    filePath, replyCode, replyString);
                
                // 通过回调报告详细错误
                if (progressCallback != null) {
                    String errorDetail = String.format("FTP响应码: %d, %s", replyCode, replyString.trim());
                    progressCallback.onError(filePath, errorDetail);
                }
            }
            return success;
        } catch (IOException e) {
            logger.error("删除文件时发生IO错误: {}, 错误: {}", filePath, e.getMessage(), e);
            if (progressCallback != null) {
                progressCallback.onError(filePath, "IO错误: " + e.getMessage());
            }
            return false;
        }
    }
    
    /**
     * 获取删除统计信息
     * @return 删除统计信息
     */
    public String getDeletionStats() {
        return String.format("已删除 %d 个文件，%d 个目录", 
                           deletedFilesCount.get(), deletedDirsCount.get());
    }
    
    /**
     * 获取已删除文件数量
     * @return 文件数量
     */
    public long getDeletedFilesCount() {
        return deletedFilesCount.get();
    }
    
    /**
     * 获取已删除目录数量
     * @return 目录数量
     */
    public long getDeletedDirsCount() {
        return deletedDirsCount.get();
    }
}
