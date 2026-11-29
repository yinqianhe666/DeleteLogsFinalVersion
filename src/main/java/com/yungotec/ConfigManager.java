package com.yungotec;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;

/**
 * 配置管理器
 * 负责读取和管理应用程序配置
 */
public class ConfigManager {
    private static final Logger logger = LogManager.getLogger(ConfigManager.class);
    private static final String CONFIG_FILE_PATH = "config/app-config.json";
    
    /**
     * 读取配置文件内容
     * @return 配置文件的JSON字符串内容
     */
    public String readConfigFile() {
        try {
            Path configPath = Paths.get(CONFIG_FILE_PATH);
            File configFile = configPath.toFile();
            
            if (!configFile.exists()) {
                logger.warn("配置文件不存在: " + CONFIG_FILE_PATH);
                return "配置文件不存在: " + CONFIG_FILE_PATH + "\n\n" +
                       "请确保配置文件存在于项目根目录的config文件夹中。";
            }
            
            // 读取文件内容
            String content = Files.readString(configPath);
            logger.info("成功读取配置文件，大小: " + content.length() + " 字符");
            
            return content;
            
        } catch (IOException e) {
            logger.error("读取配置文件失败", e);
            return "读取配置文件失败: " + e.getMessage();
        }
    }
    
    /**
     * 检查配置文件是否存在
     * @return 配置文件是否存在
     */
    public boolean configExists() {
        File configFile = new File(CONFIG_FILE_PATH);
        return configFile.exists() && configFile.isFile();
    }
    
    /**
     * 获取配置文件路径
     * @return 配置文件的完整路径
     */
    public String getConfigFilePath() {
        return new File(CONFIG_FILE_PATH).getAbsolutePath();
    }
    
    /**
     * 配置数据类
     */
    public static class AppConfig {
        public FtpConfig ftpConnection;
        public DeletionTargets deletionTargets;
        
        public static class FtpConfig {
            public String host;
            public int port;
            public String username;
            public String password;
            public int connectTimeout;
            public int dataTimeout;
            public int retryAttempts;
            public int retryDelay;
        }
        
        public static class DeletionTargets {
            public List<DirectoryConfig> clearDirectories = new ArrayList<>();
            public List<String> deleteFiles = new ArrayList<>();
            public boolean skipNonExistent;
        }
        
        public static class DirectoryConfig {
            public String path;
            public boolean keepStructure;
        }
    }
    
    /**
     * 读取并解析配置文件
     * @return 配置对象，如果失败返回null
     */
    public AppConfig loadConfig() {
        File configFile = new File(CONFIG_FILE_PATH);
        
        // 检查文件是否存在
        if (!configFile.exists()) {
            logger.error("配置文件不存在: " + CONFIG_FILE_PATH);
            return null;
        }
        
        try {
            ObjectMapper mapper = new ObjectMapper();
            JsonNode rootNode = mapper.readTree(configFile);
            
            AppConfig config = new AppConfig();
            config.ftpConnection = new AppConfig.FtpConfig();
            config.deletionTargets = new AppConfig.DeletionTargets();
            
            // 解析FTP配置
            JsonNode ftpNode = rootNode.path("ftpConnection");
            if (!ftpNode.isMissingNode()) {
                config.ftpConnection.host = ftpNode.path("host").asText("");
                config.ftpConnection.port = ftpNode.path("port").asInt(21);
                config.ftpConnection.username = ftpNode.path("username").asText("");
                config.ftpConnection.password = ftpNode.path("password").asText("");
                config.ftpConnection.connectTimeout = ftpNode.path("connectTimeout").asInt(10);
                config.ftpConnection.dataTimeout = ftpNode.path("dataTimeout").asInt(30);
                config.ftpConnection.retryAttempts = ftpNode.path("retryAttempts").asInt(3);
                config.ftpConnection.retryDelay = ftpNode.path("retryDelay").asInt(1);
            }
            
            // 解析删除目标配置
            JsonNode targetsNode = rootNode.path("deletionTargets");
            if (!targetsNode.isMissingNode()) {
                // 解析目录列表
                JsonNode dirsArray = targetsNode.path("clearDirectories");
                if (dirsArray.isArray()) {
                    for (JsonNode dirNode : dirsArray) {
                        AppConfig.DirectoryConfig dir = new AppConfig.DirectoryConfig();
                        dir.path = dirNode.path("path").asText("");
                        dir.keepStructure = dirNode.path("keepStructure").asBoolean(true);
                        if (!dir.path.isEmpty()) {
                            config.deletionTargets.clearDirectories.add(dir);
                        }
                    }
                }
                
                // 解析文件列表
                JsonNode filesArray = targetsNode.path("deleteFiles");
                if (filesArray.isArray()) {
                    for (JsonNode fileNode : filesArray) {
                        String filePath = fileNode.asText("");
                        if (!filePath.isEmpty()) {
                            config.deletionTargets.deleteFiles.add(filePath);
                        }
                    }
                }
                
                config.deletionTargets.skipNonExistent = targetsNode.path("skipNonExistent").asBoolean(true);
            }
            
            logger.info("成功加载配置: 目录数=" + config.deletionTargets.clearDirectories.size() + 
                       ", 文件数=" + config.deletionTargets.deleteFiles.size());
            return config;
            
        } catch (IOException e) {
            logger.error("读取配置文件失败", e);
            return null;
        } catch (Exception e) {
            logger.error("解析配置文件失败", e);
            return null;
        }
    }
    
    /**
     * 创建默认配置文件（仅在需要时调用）
     * @deprecated 不再自动创建，由用户手动保存配置
     */
    @Deprecated
    public void createDefaultConfigIfNotExists() {
        File configFile = new File(CONFIG_FILE_PATH);
        
        if (!configFile.exists()) {
            try {
                // 创建config目录
                File configDir = configFile.getParentFile();
                if (!configDir.exists()) {
                    configDir.mkdirs();
                }
                
                // 创建默认配置内容
                String defaultConfig = """
                    {
                      "ftpConnection": {
                        "host": "192.168.64.240",
                        "port": 6001,
                        "username": "REDACTED_FTP_USERNAME",
                        "password": "REDACTED_FTP_PASSWORD",
                        "connectTimeout": 10,
                        "dataTimeout": 30,
                        "retryAttempts": 3,
                        "retryDelay": 1
                      },
                      
                      "deletionTargets": {
                        "clearDirectories": [
                          {
                            "path": "/app/compact",
                            "keepStructure": true
                          },
                          {
                            "path": "/app/COMTRADE",
                            "keepStructure": true
                          },
                          {
                            "path": "/app/COMTRADE_CN",
                            "keepStructure": true
                          },
                          {
                            "path": "/app/COMTRADE_FHZ",
                            "keepStructure": true
                          },
                          {
                            "path": "/app/HISTORY",
                            "keepStructure": true
                          },
                          {
                            "path": "/app/data/data",
                            "keepStructure": true
                          }
                        ],
                        "deleteFiles": [
                          "/app/data/data/log_err.txt",
                          "/app/data/data/log_Ink_event.txt",
                          "/app/data/data/log_printf.txt",
                          "/app/data/data/log_soe.txt",
                          "/app/data/data/log_yx.txt",
                          "/app/data/data/log_operate.txt"
                        ],
                        "skipNonExistent": true
                      }
                    }
                    """;
                
                Files.writeString(configFile.toPath(), defaultConfig);
                logger.info("创建默认配置文件: " + configFile.getAbsolutePath());
                
            } catch (IOException e) {
                logger.error("创建默认配置文件失败", e);
            }
        }
    }
}
