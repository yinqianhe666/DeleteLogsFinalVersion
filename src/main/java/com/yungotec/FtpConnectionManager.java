package com.yungotec;

import org.apache.commons.net.MalformedServerReplyException;
import org.apache.commons.net.ftp.FTP;
import org.apache.commons.net.ftp.FTPClient;
import org.apache.commons.net.ftp.FTPConnectionClosedException;
import org.apache.commons.net.ftp.FTPReply;
import org.apache.logging.log4j.Logger;

import java.io.EOFException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.Objects;

/**
 * FTP连接管理器。所有网络方法由同一个后台删除线程顺序调用。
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
    private String lastError = "";

    public interface ConnectionProgressCallback {
        void onConnectionAttempt(int attempt, int maxAttempts);
        void onConnectionFailed(int attempt, String error);
        void onConnectionSuccess();
    }

    private ConnectionProgressCallback progressCallback;

    public FtpConnectionManager() {
        setConfig();
        this.ftpClient = new A35FtpClient();
    }

    private void setConfig() {
        this.host = "192.168.64.240";
        this.port = 6001;
        this.username = "REDACTED_FTP_USERNAME";
        this.password = "REDACTED_FTP_PASSWORD";
        this.connectTimeout = 10000;
        this.dataTimeout = 30000;
        this.maxRetryAttempts = 3;
        this.retryDelay = 1000;
    }

    public void updateConfig(String host, int port, String username, String password,
                             int connectTimeout, int dataTimeout,
                             int retryAttempts, int retryDelay) {
        boolean sessionChanged = !Objects.equals(this.host, host) || this.port != port
                || !Objects.equals(this.username, username) || !Objects.equals(this.password, password)
                || this.connectTimeout != connectTimeout || this.dataTimeout != dataTimeout;
        if (sessionChanged) {
            // Called by the deletion worker: never retain a session for an old endpoint.
            abortConnection();
        }
        this.host = host;
        this.port = port;
        this.username = username;
        this.password = password;
        this.connectTimeout = connectTimeout;
        this.dataTimeout = dataTimeout;
        this.maxRetryAttempts = retryAttempts;
        this.retryDelay = retryDelay;
        logger.info("FTP配置已更新: {}:{}", host, port);
    }

    public void setProgressCallback(ConnectionProgressCallback callback) {
        this.progressCallback = callback;
    }

    public boolean connect() {
        return connect(getMaxRetryAttempts());
    }

    /**
     * 保留有效会话；仅通信失败会按配置次数重新建立连接。
     */
    public boolean connect(int retryCount) {
        if (isConnected()) {
            return true;
        }
        int attempts = Math.max(1, retryCount);
        for (int attempt = 1; attempt <= attempts; attempt++) {
            if (Thread.currentThread().isInterrupted()) {
                lastError = "FTP连接已取消";
                abortConnection();
                return false;
            }
            // 失败的连接可能仍持有 socket，必须先释放才能创建新会话。
            abortConnection();
            ftpClient = new A35FtpClient();
            int effectiveConnectTimeout = connectTimeout > 0 ? connectTimeout : 10000;
            int effectiveReadTimeout = dataTimeout > 0 ? dataTimeout : 30000;
            ftpClient.setConnectTimeout(effectiveConnectTimeout);
            ftpClient.setDefaultTimeout(effectiveReadTimeout);
            ftpClient.setDataTimeout(Duration.ofMillis(effectiveReadTimeout));
            if (progressCallback != null) {
                progressCallback.onConnectionAttempt(attempt, attempts);
            } else {
                uiLogger.info("正在连接FTP服务器 %s:%d (第%d次尝试，最多%d次)...", host, port, attempt, attempts);
            }
            try {
                ftpClient.connect(host, port);
                ftpClient.setSoTimeout(effectiveReadTimeout);
                requirePositiveReply("FTP服务器拒绝连接");
                if (!ftpClient.login(username, password)) {
                    throw replyFailure("FTP登录失败");
                }
                ftpClient.enterLocalPassiveMode();
                if (!ftpClient.setFileType(FTP.BINARY_FILE_TYPE)) {
                    throw replyFailure("FTP二进制模式设置失败");
                }
                lastError = "";
                logger.info("FTP连接成功: {}:{}", host, port);
                if (progressCallback != null) {
                    progressCallback.onConnectionSuccess();
                } else {
                    uiLogger.connectionSuccess();
                }
                return true;
            } catch (IOException e) {
                lastError = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                logger.error("FTP连接失败 (第{}次尝试): {}", attempt, lastError);
                if (progressCallback != null) {
                    progressCallback.onConnectionFailed(attempt, lastError);
                } else {
                    uiLogger.connectionFailed(attempt, lastError);
                }
                abortConnection();
                if (!isRecoverable(e)) {
                    String reason = e instanceof MalformedServerReplyException
                            ? "未识别的FTP响应，不能安全继续解析"
                            : "FTP服务器返回不可重试的错误";
                    uiLogger.error("停止重试: %s；已尝试%d次，配置上限%d次。原因: %s",
                            reason, attempt, attempts, lastError);
                    break;
                }
                if (attempt == attempts) {
                    uiLogger.error("FTP连接重试已达上限%d次。原因: %s", attempts, lastError);
                }
                if (attempt < attempts) {
                    try {
                        sleepBeforeRetry();
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        lastError = "FTP连接已取消";
                        return false;
                    }
                }
            }
        }
        logger.error("FTP连接未能完成: {}", lastError);
        return false;
    }

    private void requirePositiveReply(String message) throws ReplyFailure {
        if (!FTPReply.isPositiveCompletion(ftpClient.getReplyCode())) {
            throw replyFailure(message);
        }
    }

    private ReplyFailure replyFailure(String message) {
        return new ReplyFailure(ftpClient.getReplyCode(),
                message + " (" + ftpClient.getReplyCode() + "): " + ftpClient.getReplyString().trim());
    }

    /** 仅检查本地状态，不在 UI 或任务之间额外发送 NOOP。 */
    public boolean isConnected() {
        return ftpClient != null && ftpClient.isConnected();
    }

    public boolean reconnect() {
        logger.info("释放异常会话并重新连接FTP服务器...");
        abortConnection();
        return connect();
    }

    /** 异常会话直接关闭，避免 QUIT 再次等待无响应的控制通道。 */
    public void abortConnection() {
        if (ftpClient != null) {
            try {
                ftpClient.disconnect();
            } catch (IOException e) {
                logger.debug("释放FTP会话时发生错误: {}", e.getMessage());
            }
        }
    }

    /** 正常退出也必须在注销失败时释放底层 socket。 */
    public void disconnect() {
        try {
            if (isConnected() && !Thread.currentThread().isInterrupted()) {
                ftpClient.logout();
            }
        } catch (IOException e) {
            logger.warn("FTP注销失败: {}", e.getMessage());
        } finally {
            abortConnection();
        }
    }

    public FTPClient getFtpClient() {
        return ftpClient;
    }

    public String getConnectionInfo() {
        return String.format("%s:%d (%s)", host, port, username);
    }

    public int getMaxRetryAttempts() {
        return Math.max(1, maxRetryAttempts);
    }

    public int getRetryDelay() {
        return Math.max(0, retryDelay);
    }

    public String getLastError() {
        return lastError;
    }

    public void sleepBeforeRetry() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedException("FTP操作已取消");
        }
        Thread.sleep(getRetryDelay());
    }

    /** 只对通信故障及 FTP 临时失败恢复；权限/认证/未知协议错误直接报告。 */
    public boolean isRecoverable(IOException error) {
        if (error instanceof MalformedServerReplyException) {
            return false;
        }
        if (error instanceof ReplyFailure) {
            int code = ((ReplyFailure) error).getReplyCode();
            return code >= 400 && code < 500;
        }
        if (error instanceof SocketTimeoutException || error instanceof SocketException
                || error instanceof EOFException || error instanceof FTPConnectionClosedException) {
            return true;
        }
        if (error instanceof InterruptedIOException) {
            return false;
        }
        return error.getCause() instanceof IOException && isRecoverable((IOException) error.getCause());
    }

    public static class ReplyFailure extends IOException {
        private final int replyCode;

        public ReplyFailure(int replyCode, String message) {
            super(message);
            this.replyCode = replyCode;
        }

        public int getReplyCode() {
            return replyCode;
        }
    }
}
