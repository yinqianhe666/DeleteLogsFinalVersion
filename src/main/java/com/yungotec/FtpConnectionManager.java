package com.yungotec;

import org.apache.commons.net.ftp.FTP;
import org.apache.commons.net.ftp.FTPClient;
import org.apache.commons.net.ftp.FTPReply;
import org.apache.logging.log4j.Logger;

import java.io.IOException;

/**
 * FTP连接管理器
 * 负责FTP连接的建立、维护和断开
 */
public class FtpConnectionManager {
    private static final Logger logger = org.apache.logging.log4j.LogManager.getLogger(FtpConnectionManager.class);
    private final com.yungotec.LogManager uiLogger = com.yungotec.LogManager.getInstance();
    
    private FTPClient ftpClient;
    private String host;
    private int port;
    private String username;
    private String password;
    private int connectTimeout;
    private int dataTimeout;
    private int maxRetryAttempts;
    private int retryDelay;
    
    // 连接进度回调接口
    public interface ConnectionProgressCallback {
        void onConnectionAttempt(int attempt, int maxAttempts);
        void onConnectionFailed(int attempt, String error);
        void onConnectionSuccess();
    }
    
    private ConnectionProgressCallback progressCallback;
    
    public FtpConnectionManager() {
        setConfig();
        this.ftpClient = new FTPClient();
    }
    
    /**
     * 设置FTP连接参数（默认值）
     */
    private void setConfig() {
        this.host = "192.168.64.240";
        this.port = 6001;
        this.username = "root";
        this.password = "hhrhl123@";
        this.connectTimeout = 10000;  // 毫秒
        this.dataTimeout = 30000;     // 毫秒  
        this.maxRetryAttempts = 3;
        this.retryDelay = 1000;       // 1秒 = 1000毫秒
    }
    
    /**
     * 更新FTP连接参数
     */
    public void updateConfig(String host, int port, String username, String password,
                           int connectTimeout, int dataTimeout, 
                           int retryAttempts, int retryDelay) {
        this.host = host;
        this.port = port;
        this.username = username;
        this.password = password;
        this.connectTimeout = connectTimeout;
        this.dataTimeout = dataTimeout;
        this.maxRetryAttempts = retryAttempts;
        this.retryDelay = retryDelay;
        
        logger.info("FTP配置已更新: " + host + ":" + port);
    }
    
    /**
     * 设置连接进度回调
     */
    public void setProgressCallback(ConnectionProgressCallback callback) {
        this.progressCallback = callback;
    }
    
    /**
     * 建立FTP连接
     * @return 连接是否成功
     */
    public boolean connect() {
        return connect(maxRetryAttempts);
    }
    
    /**
     * 建立FTP连接（带重试）
     * @param retryCount 重试次数
     * @return 连接是否成功
     */
    public boolean connect(int retryCount) {
        for (int attempt = 1; attempt <= retryCount; attempt++) {
            try {
                logger.info("尝试连接FTP服务器: {}:{} (第{}次尝试)", host, port, attempt);
                
                // 直接推送日志到UI
                uiLogger.connectionAttempt(host, port, attempt, retryCount);
                
                // 同时保留回调（为了兼容性）
                if (progressCallback != null) {
                    progressCallback.onConnectionAttempt(attempt, retryCount);
                }
                
                // 设置超时时间
                ftpClient.setConnectTimeout(connectTimeout);
                ftpClient.setDataTimeout(dataTimeout);
                
                // 连接服务器
                ftpClient.connect(host, port);
                
                // 检查连接状态
                int replyCode = ftpClient.getReplyCode();
                if (!FTPReply.isPositiveCompletion(replyCode)) {
                    String error = "FTP服务器拒绝连接，回复代码: " + replyCode;
                    logger.error(error);
                    
                    // 直接推送错误日志到UI
                    uiLogger.connectionFailed(attempt, error);
                    
                    if (progressCallback != null) {
                        progressCallback.onConnectionFailed(attempt, error);
                    }
                    ftpClient.disconnect();
                    continue;
                }
                
                // 登录
                boolean loginSuccess = ftpClient.login(username, password);
                if (!loginSuccess) {
                    String error = "FTP登录失败，用户名: " + username;
                    logger.error(error);
                    
                    // 直接推送错误日志到UI
                    uiLogger.connectionFailed(attempt, error);
                    
                    if (progressCallback != null) {
                        progressCallback.onConnectionFailed(attempt, error);
                    }
                    ftpClient.disconnect();
                    continue;
                }
                
                // 设置FTP模式
                ftpClient.enterLocalPassiveMode();  // 使用被动模式，避免防火墙问题
                ftpClient.setFileType(FTP.BINARY_FILE_TYPE);  // 二进制传输模式
                
                // 获取并记录当前工作目录
                String pwd = ftpClient.printWorkingDirectory();
                logger.info("FTP连接成功: {}:{}, 当前目录: {}", host, port, pwd);
                
                // 直接推送成功日志到UI
                uiLogger.connectionSuccess();
                
                if (progressCallback != null) {
                    progressCallback.onConnectionSuccess();
                }
                return true;
                
            } catch (IOException e) {
                String error = e.getMessage();
                logger.error("FTP连接失败 (第{}次尝试): {}", attempt, error);
                
                // 直接推送错误日志到UI
                uiLogger.connectionFailed(attempt, error);
                
                if (progressCallback != null) {
                    progressCallback.onConnectionFailed(attempt, error);
                }
                if (attempt < retryCount) {
                    try {
                        Thread.sleep(retryDelay);  // 使用固定的延迟时间
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return false;
                    }
                }
            }
        }
        
        logger.error("FTP连接失败，已尝试{}次", retryCount);
        return false;
    }
    
    /**
     * 检查FTP连接是否有效
     * @return 连接是否有效
     */
    public boolean isConnected() {
        if (ftpClient == null) {
            return false;
        }
        
        try {
            return ftpClient.isConnected() && ftpClient.sendNoOp();
        } catch (IOException e) {
            logger.debug("FTP连接检查失败: {}", e.getMessage());
            return false;
        }
    }
    
    /**
     * 重新连接FTP服务器
     * @return 重连是否成功
     */
    public boolean reconnect() {
        logger.info("尝试重新连接FTP服务器...");
        disconnect();
        return connect();
    }
    
    /**
     * 断开FTP连接
     */
    public void disconnect() {
        if (ftpClient != null && ftpClient.isConnected()) {
            try {
                ftpClient.logout();
                ftpClient.disconnect();
                logger.info("FTP连接已断开");
            } catch (IOException e) {
                logger.warn("断开FTP连接时发生错误: {}", e.getMessage());
            }
        }
    }
    
    /**
     * 获取FTP客户端实例
     * @return FTP客户端
     */
    public FTPClient getFtpClient() {
        return ftpClient;
    }
    
    /**
     * 获取连接信息
     * @return 连接信息字符串
     */
    public String getConnectionInfo() {
        return String.format("%s:%d (%s)", host, port, username);
    }
}
