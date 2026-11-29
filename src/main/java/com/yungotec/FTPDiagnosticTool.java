package com.yungotec;

import org.apache.commons.net.ftp.FTP;
import org.apache.commons.net.ftp.FTPClient;
import org.apache.commons.net.ftp.FTPFile;
import org.apache.commons.net.ftp.FTPReply;

import java.io.IOException;

/**
 * FTP诊断工具
 * 用于检查FTP连接和文件状态
 */
public class FTPDiagnosticTool {
    
    /**
     * 诊断FTP路径
     */
    public static void diagnosePath(String host, int port, String username, String password, String path) {
        FTPClient ftpClient = new FTPClient();
        
        try {
            System.out.println("=== FTP诊断工具 ===");
            System.out.println("目标: " + host + ":" + port);
            System.out.println("路径: " + path);
            System.out.println("用户: " + username);
            System.out.println("--------------------");
            
            // 连接FTP服务器
            ftpClient.setConnectTimeout(10000);
            ftpClient.connect(host, port);
            
            int replyCode = ftpClient.getReplyCode();
            if (!FTPReply.isPositiveCompletion(replyCode)) {
                System.err.println("连接失败，响应码: " + replyCode);
                return;
            }
            
            // 登录
            boolean loginSuccess = ftpClient.login(username, password);
            if (!loginSuccess) {
                System.err.println("登录失败");
                return;
            }
            
            System.out.println("✓ 连接和登录成功");
            
            // 获取当前工作目录
            String currentDir = ftpClient.printWorkingDirectory();
            System.out.println("当前工作目录: " + currentDir);
            
            // 分析路径
            System.out.println("\n路径分析: " + path);
            
            // 尝试获取父目录
            String parentPath = path.substring(0, path.lastIndexOf('/'));
            if (parentPath.isEmpty()) parentPath = "/";
            
            // 检查父目录
            System.out.println("父目录: " + parentPath);
            FTPFile[] parentFiles = ftpClient.listFiles(parentPath);
            if (parentFiles != null && parentFiles.length > 0) {
                System.out.println("✓ 父目录存在，包含 " + parentFiles.length + " 个项目:");
                int count = 0;
                for (FTPFile file : parentFiles) {
                    if (count++ < 10) {  // 只显示前10个
                        System.out.println("  " + (file.isDirectory() ? "[目录] " : "[文件] ") 
                            + file.getName() 
                            + " (权限: " + file.getRawListing() + ")");
                    }
                }
                if (count > 10) {
                    System.out.println("  ... 还有 " + (count - 10) + " 个项目");
                }
            } else {
                System.out.println("✗ 父目录不存在或为空");
            }
            
            // 检查目标文件
            System.out.println("\n检查目标文件: " + path);
            FTPFile[] targetFiles = ftpClient.listFiles(path);
            if (targetFiles != null && targetFiles.length > 0) {
                System.out.println("✓ 文件存在");
                FTPFile targetFile = targetFiles[0];
                System.out.println("  类型: " + (targetFile.isDirectory() ? "目录" : "文件"));
                System.out.println("  大小: " + targetFile.getSize() + " 字节");
                System.out.println("  权限: " + targetFile.getRawListing());
                
                // 尝试删除
                System.out.println("\n尝试删除文件...");
                boolean deleted = ftpClient.deleteFile(path);
                if (deleted) {
                    System.out.println("✓ 文件删除成功");
                } else {
                    System.out.println("✗ 文件删除失败");
                    System.out.println("  FTP响应码: " + ftpClient.getReplyCode());
                    System.out.println("  FTP响应信息: " + ftpClient.getReplyString());
                }
            } else {
                System.out.println("✗ 文件不存在");
                
                // 尝试创建测试文件
                System.out.println("\n可能的原因:");
                System.out.println("1. 文件路径错误");
                System.out.println("2. 文件已被删除");
                System.out.println("3. 没有访问权限");
            }
            
            // 断开连接
            ftpClient.logout();
            ftpClient.disconnect();
            
        } catch (IOException e) {
            System.err.println("诊断过程出错: " + e.getMessage());
            e.printStackTrace();
        } finally {
            if (ftpClient.isConnected()) {
                try {
                    ftpClient.disconnect();
                } catch (IOException e) {
                    // 忽略
                }
            }
        }
    }
    
    /**
     * 诊断多种路径格式
     */
    public static void testDifferentPaths(String host, int port, String username, String password, String targetFile) {
        FTPClient ftpClient = new FTPClient();
        
        try {
            System.out.println("=== 测试不同的路径格式 ===");
            System.out.println("目标文件: " + targetFile);
            
            // 连接并登录
            ftpClient.setConnectTimeout(10000);
            ftpClient.connect(host, port);
            if (!FTPReply.isPositiveCompletion(ftpClient.getReplyCode())) {
                System.err.println("连接失败");
                return;
            }
            
            if (!ftpClient.login(username, password)) {
                System.err.println("登录失败");
                return;
            }
            
            // 设置被动模式
            ftpClient.enterLocalPassiveMode();
            ftpClient.setFileType(FTP.BINARY_FILE_TYPE);
            
            String pwd = ftpClient.printWorkingDirectory();
            System.out.println("当前工作目录: " + pwd);
            System.out.println("--------------------");
            
            // 测试不同的路径格式
            String[] pathVariations = {
                targetFile,                           // 原始路径: /app/data/data/log_yx.txt
                targetFile.substring(1),              // 去掉开头的/: app/data/data/log_yx.txt
                "." + targetFile,                     // 加上./: ./app/data/data/log_yx.txt
                pwd + targetFile,                      // 加上当前目录: /current/dir/app/data/data/log_yx.txt
            };
            
            for (String testPath : pathVariations) {
                System.out.println("\n测试路径: " + testPath);
                
                // 尝试listFiles
                FTPFile[] files = ftpClient.listFiles(testPath);
                if (files != null && files.length > 0) {
                    System.out.println("  ✓ listFiles找到文件");
                } else {
                    System.out.println("  ✗ listFiles未找到文件");
                }
                
                // 尝试直接删除
                boolean deleted = ftpClient.deleteFile(testPath);
                if (deleted) {
                    System.out.println("  ✓ 删除成功！");
                    break;  // 成功了就停止
                } else {
                    System.out.println("  ✗ 删除失败");
                    System.out.println("    响应码: " + ftpClient.getReplyCode());
                    System.out.println("    响应信息: " + ftpClient.getReplyString());
                }
            }
            
            ftpClient.logout();
            ftpClient.disconnect();
            
        } catch (IOException e) {
            e.printStackTrace();
        }
    }
    
    /**
     * 主方法 - 用于独立运行诊断
     */
    public static void main(String[] args) {
        // 使用配置中的参数
        String host = "192.168.64.240";
        int port = 6001;
        String username = "REDACTED_FTP_USERNAME";
        String password = "REDACTED_FTP_PASSWORD";
        String path = "/app/data/data/log_yx.txt";
        
        // 先诊断路径
        diagnosePath(host, port, username, password, path);
        
        System.out.println("\n\n");
        
        // 测试不同的路径格式
        testDifferentPaths(host, port, username, password, path);
    }
}
