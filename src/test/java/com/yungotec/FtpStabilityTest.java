package com.yungotec;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.swing.SwingUtilities;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** Integration tests against a loopback-only FTP peer, including real socket failures. */
@Timeout(30)
class FtpStabilityTest {
    private FtpConnectionManager connection(LocalFtpServer server) {
        FtpConnectionManager manager = new FtpConnectionManager();
        manager.updateConfig(server.host(), server.port(), "test", "test", 300, 300, 3, 10);
        return manager;
    }

    private FtpConnectionManager connected(LocalFtpServer server) {
        FtpConnectionManager manager = connection(server);
        assertTrue(manager.connect(), manager.getLastError());
        return manager;
    }

    @Test void a35KnownNoiseIsFilteredAndFollowingRepliesRemainAligned() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer()) {
            server.typeNoise("## Error: \"updapp\" not defined\r\n## Error: \"updall\" not defined\r\n");
            FtpConnectionManager manager = connected(server);
            try {
                assertEquals(200, manager.getFtpClient().getReplyCode());
                assertTrue(manager.getFtpClient().sendNoOp());
                assertEquals(200, manager.getFtpClient().getReplyCode());
                assertFalse(manager.getFtpClient().deleteFile("/absent.log"));
                assertEquals(550, manager.getFtpClient().getReplyCode());
            } finally { manager.disconnect(); }
        }
    }

    @Test void a35DeviceSingleQuotedWireReplyKeepsTheFollowingStandardReply() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer()) {
            server.typeNoise("## Error: 'updapp' not defined\r\n## Error: 'updall' not defined\r\n");
            FtpConnectionManager manager = connection(server);
            try {
                assertTrue(manager.connect(), manager.getLastError());
                assertEquals(200, manager.getFtpClient().getReplyCode());
                assertTrue(manager.getFtpClient().sendNoOp());
                assertEquals(200, manager.getFtpClient().getReplyCode());
            } finally { manager.disconnect(); }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "## Error: 'updapp' not defined\r\n## Error: 'updall' not defined\r\n",
            "## Error: \"updapp\" not defined\r\n## Error: \"updall\" not defined\r\n",
            " \t##\tError:\t'updapp'\tnot\tdefined  \r\n  ##  Error:  \"updall\"  not  defined\t\r\n",
            "## Error: 'updall' not defined\r\n",
            "\t## Error: \"updapp\" not defined \t\r\n"
    })
    void a35RecognizesOnlyTheKnownDiagnosticsAcrossQuoteAndWhitespaceVariants(String noise) throws Exception {
        try (LocalFtpServer server = new LocalFtpServer()) {
            server.typeNoise(noise);
            FtpConnectionManager manager = connected(server);
            try {
                assertEquals(200, manager.getFtpClient().getReplyCode());
                assertTrue(manager.getFtpClient().sendNoOp());
                assertFalse(manager.getFtpClient().deleteFile("/absent.log"));
                assertEquals(550, manager.getFtpClient().getReplyCode());
                assertEquals(1, server.sessions());
            } finally { manager.disconnect(); }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "## Error: 'other' not defined\r\n",
            "## Error: \"updapp_extra\" not defined\r\n",
            "## Error: 'UPDAPP' not defined\r\n",
            "notice ## Error: 'updapp' not defined\r\n",
            "## Error: 'updapp' not defined unexpected\r\n",
            "## Error: 'updapp\" not defined\r\n",
            "## Error: updall not defined\r\n"
    })
    void a35DoesNotSuppressOtherCommandsPrefixesSuffixesOrMismatchedQuotes(String noise) throws Exception {
        try (LocalFtpServer server = new LocalFtpServer()) {
            server.typeNoise(noise);
            FtpConnectionManager manager = connection(server);
            try {
                assertFalse(manager.connect());
                assertFalse(manager.isConnected());
                assertEquals(1, server.sessions(), "An unknown protocol error must not be disguised as a communication retry");
                assertTrue(manager.getLastError().contains("Could not parse response code"));
            } finally { manager.disconnect(); }
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {500, 550})
    void a35KnownNoiseCannotTurnARealNegativeTypeReplyIntoSuccess(int replyCode) throws Exception {
        try (LocalFtpServer server = new LocalFtpServer()) {
            server.typeNoise("## Error: 'updapp' not defined\r\n## Error: 'updall' not defined\r\n");
            server.typeReplyCode(replyCode);
            FtpConnectionManager manager = connection(server);
            AtomicInteger successes = new AtomicInteger();
            manager.setProgressCallback(new ConnectionEvents() {
                @Override public void onConnectionSuccess() { successes.incrementAndGet(); }
            });
            try {
                assertFalse(manager.connect());
                assertFalse(manager.isConnected());
                assertTrue(manager.getLastError().contains(String.valueOf(replyCode)), manager.getLastError());
                assertEquals(0, successes.get());
                assertEquals(1, server.sessions());
            } finally { manager.disconnect(); }
        }
    }

    @Test void changedIpAndPortReleaseTheOldSessionAndUseTheSameA35CompatibilityClient() throws Exception {
        try (LocalFtpServer first = new LocalFtpServer("127.0.0.1");
             LocalFtpServer second = new LocalFtpServer("127.0.0.2")) {
            first.typeNoise("## Error: \"updapp\" not defined\r\n## Error: \"updall\" not defined\r\n");
            second.typeNoise("## Error: 'updapp' not defined\r\n## Error: 'updall' not defined\r\n");
            first.file("/same.log");
            second.file("/same.log");
            FtpConnectionManager manager = connected(first);
            try {
                manager.updateConfig(second.host(), second.port(), "test", "test", 300, 300, 3, 10);
                assertTrue(manager.connect(), manager.getLastError());
                assertEquals(second.host(), manager.getFtpClient().getRemoteAddress().getHostAddress());
                assertEquals(second.port(), manager.getFtpClient().getRemotePort());
                assertTrue(manager.getFtpClient().deleteFile("/same.log"));
                assertTrue(first.exists("/same.log"), "A changed endpoint must never mutate the previous device");
                assertFalse(second.exists("/same.log"));
                assertEquals(1, first.sessions());
                assertEquals(1, second.sessions());
                awaitClosed(first);
            } finally { manager.disconnect(); }
        }
    }

    @Test void unchangedEndpointDoesNotCreateAnUnnecessarySecondSession() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer()) {
            server.typeNoise("## Error: 'updapp' not defined\r\n## Error: 'updall' not defined\r\n");
            FtpConnectionManager manager = connected(server);
            try {
                manager.updateConfig(server.host(), server.port(), "test", "test", 300, 300, 3, 10);
                assertTrue(manager.connect(), manager.getLastError());
                assertTrue(manager.getFtpClient().sendNoOp());
                assertEquals(1, server.sessions());
            } finally { manager.disconnect(); }
        }
    }

    @Test void automaticReconnectUsesTheSingleQuoteCompatibilityParserAgain() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer()) {
            server.typeNoise("## Error: 'updapp' not defined\r\n## Error: 'updall' not defined\r\n");
            server.file("/logs/a.log");
            server.file("/logs/b.log");
            server.inject("/logs/a.log", LocalFtpServer.Failure.DROP_AFTER_DELETE, 1);
            FtpConnectionManager manager = connected(server);
            try {
                FtpFileDeleter deleter = new FtpFileDeleter(manager, true);
                assertTrue(deleter.clearDirectory("/logs", true), deleter.getFailures().toString());
                assertEquals(2, deleter.getDeletedFilesCount());
                assertEquals(2, server.sessions());
                assertEquals(1, server.attempts("/logs/a.log"));
                assertTrue(manager.getFtpClient().sendNoOp());
                assertEquals(200, manager.getFtpClient().getReplyCode());
            } finally { manager.disconnect(); }
        }
    }

    @Test void threeTemporaryInitializationFailuresUseThreeAttemptsAndOneLogPerEvent() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer(); LogCapture logs = new LogCapture()) {
            server.typeNoise("## Error: 'updapp' not defined\r\n## Error: 'updall' not defined\r\n");
            server.failTypeTemporarily(3, 421);
            FtpConnectionManager manager = connection(server);
            List<Integer> attempts = new CopyOnWriteArrayList<>();
            List<Integer> limits = new CopyOnWriteArrayList<>();
            AtomicInteger failures = new AtomicInteger();
            AtomicInteger successes = new AtomicInteger();
            manager.setProgressCallback(new ConnectionEvents() {
                @Override public void onConnectionAttempt(int attempt, int maxAttempts) { attempts.add(attempt); limits.add(maxAttempts); }
                @Override public void onConnectionFailed(int attempt, String error) { failures.incrementAndGet(); }
                @Override public void onConnectionSuccess() { successes.incrementAndGet(); }
            });
            try {
                assertFalse(manager.connect());
                logs.flush();
                assertEquals(List.of(1, 2, 3), attempts);
                assertEquals(List.of(3, 3, 3), limits);
                assertEquals(3, failures.get());
                assertEquals(0, successes.get());
                assertEquals(3, server.sessions());
                long fallbackAttempts = logs.messages.stream().filter(text -> text.contains("正在连接FTP服务器")).count();
                long fallbackFailures = logs.messages.stream().filter(text -> text.matches("(?s)第[123]次连接失败:.*")).count();
                assertEquals(0, fallbackAttempts, "Registered UI callbacks own these displayed events");
                assertEquals(0, fallbackFailures, "The same failure must not arrive through callback and LogManager");
                assertEquals(3, attempts.size() + fallbackAttempts);
                assertEquals(3, failures.get() + fallbackFailures);
                assertEquals(0, logs.messages.stream().filter(text -> text.equals("FTP连接成功！")).count());
                assertTrue(manager.getLastError().contains("421"));
            } finally { manager.disconnect(); }
            awaitClosed(server);
        }
    }

    @Test void anEarlySocketDropCanRetryAndLogOnlyOneSuccessfulConnection() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer(); LogCapture logs = new LogCapture()) {
            server.typeNoise("## Error: 'updapp' not defined\r\n## Error: 'updall' not defined\r\n");
            server.disconnectBeforeTypeReply(1);
            FtpConnectionManager manager = connection(server);
            try {
                assertTrue(manager.connect(), manager.getLastError());
                logs.flush();
                assertEquals(2, server.sessions());
                assertEquals(2, logs.messages.stream().filter(text -> text.contains("正在连接FTP服务器")).count());
                assertEquals(1, logs.messages.stream().filter(text -> text.startsWith("第1次连接失败:")).count());
                assertEquals(1, logs.messages.stream().filter(text -> text.equals("FTP连接成功！")).count());
                assertTrue(logs.messages.stream().filter(text -> text.contains("正在连接FTP服务器")).allMatch(text -> text.contains("最多3次")));
                assertTrue(manager.getFtpClient().sendNoOp());
            } finally { manager.disconnect(); }
        }
    }

    @Test void unknownProtocolFailureStopsEarlyWithAReasonInsteadOfClaimingThreeAttempts() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer(); LogCapture logs = new LogCapture()) {
            server.typeNoise("## Error: 'unrelated' not defined\r\n");
            FtpConnectionManager manager = connection(server);
            try {
                assertFalse(manager.connect());
                logs.flush();
                assertEquals(1, server.sessions());
                assertEquals(1, logs.messages.stream().filter(text -> text.contains("正在连接FTP服务器")).count());
                assertEquals(1, logs.messages.stream().filter(text -> text.startsWith("第1次连接失败:")).count());
                assertTrue(logs.messages.stream().anyMatch(text -> text.contains("停止") && text.contains("重试") && text.contains("已尝试1次")), logs.messages.toString());
                assertTrue(logs.messages.stream().noneMatch(text -> text.contains("已尝试3次")), logs.messages.toString());
            } finally { manager.disconnect(); }
        }
    }

    @Test void registeredStateCallbacksAndFallbackLogsCannotPublishSuccessTwice() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer(); LogCapture logs = new LogCapture()) {
            server.typeNoise("## Error: 'updapp' not defined\r\n## Error: 'updall' not defined\r\n");
            FtpConnectionManager manager = connection(server);
            AtomicInteger attempts = new AtomicInteger();
            AtomicInteger successes = new AtomicInteger();
            manager.setProgressCallback(new ConnectionEvents() {
                @Override public void onConnectionAttempt(int attempt, int maxAttempts) { attempts.incrementAndGet(); }
                @Override public void onConnectionSuccess() { successes.incrementAndGet(); }
            });
            try {
                assertTrue(manager.connect(), manager.getLastError());
                logs.flush();
                long fallbackAttempts = logs.messages.stream().filter(text -> text.contains("正在连接FTP服务器")).count();
                long fallbackSuccesses = logs.messages.stream().filter(text -> text.equals("FTP连接成功！")).count();
                assertEquals(1, attempts.get());
                assertEquals(1, successes.get());
                assertEquals(0, fallbackAttempts);
                assertEquals(0, fallbackSuccesses);
                assertEquals(1, successes.get() + fallbackSuccesses);
            } finally { manager.disconnect(); }
        }
    }

    @Test void standard980RepliesAndErrorsArePreserved() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer()) {
            FtpConnectionManager manager = connected(server);
            try {
                assertTrue(manager.getFtpClient().sendNoOp());
                assertFalse(manager.getFtpClient().deleteFile("/absent.log"));
                assertEquals(550, manager.getFtpClient().getReplyCode());
                assertTrue(manager.getFtpClient().getReplyString().contains("No such file"));
            } finally { manager.disconnect(); }
            assertEquals(1, server.sessions());
        }
    }

    @Test void unknownNonstandardTextIsNotSuppressed() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer()) {
            server.typeNoise("## Error: \"other\" not defined\r\n");
            FtpConnectionManager manager = connection(server);
            try {
                assertFalse(manager.connect());
                assertFalse(manager.isConnected());
                assertFalse(manager.getLastError().isBlank());
            } finally { manager.disconnect(); }
            assertTrue(server.sessions() <= 3);
        }
    }

    @Test void anUnrelatedBlankReplyIsNotSilentlyDiscarded() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer()) {
            server.typeNoise("\r\n");
            FtpConnectionManager manager = connection(server);
            try {
                assertFalse(manager.connect());
                assertFalse(manager.isConnected());
            } finally { manager.disconnect(); }
        }
    }

    @Test void permanentLoginFailureDoesNotClaimSuccessOrLeaveASession() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer()) {
            server.rejectLogin();
            FtpConnectionManager manager = connection(server);
            try {
                assertFalse(manager.connect());
                assertFalse(manager.isConnected());
            } finally { manager.disconnect(); }
            assertEquals(1, server.sessions(), "Authentication refusal is not a transient socket error");
            awaitClosed(server);
        }
    }

    @Test void deletes1500FilesOnceAndKeepsEveryDirectoryWithOneSession() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer()) {
            for (int i = 0; i < 1500; i++) server.file("/logs/sub" + (i % 3) + "/log_" + i + ".txt");
            server.directory("/logs/empty");
            FtpConnectionManager manager = connected(server);
            try {
                FtpFileDeleter deleter = new FtpFileDeleter(manager, true);
                AtomicInteger notifications = new AtomicInteger();
                Set<String> notifiedPaths = ConcurrentHashMap.newKeySet();
                deleter.setProgressCallback(new FileEvents() {
                    @Override public void onFileDeleted(String path) {
                        assertTrue(notifiedPaths.add(path), "Duplicate deletion notification: " + path);
                        notifications.incrementAndGet();
                    }
                });
                assertTrue(deleter.clearDirectory("/logs", true), deleter.getFailures().toString());
                assertEquals(1500, deleter.getDeletedFilesCount());
                assertEquals(1500, notifications.get());
                assertEquals(1500, server.totalDeleteAttempts());
                assertEquals(0, server.fileCount());
                assertEquals(0, deleter.getDeletedDirsCount());
                assertTrue(server.exists("/logs"));
                assertTrue(server.exists("/logs/empty"));
                assertTrue(server.exists("/logs/sub0"));
                assertTrue(deleter.getFailures().isEmpty());
                assertEquals(1, server.sessions());
                assertEquals(1, server.maxSessions());
                assertTrue(server.commands().stream().noneMatch(command -> command.matches("\\d+ (CWD|PWD).*")));
            } finally { manager.disconnect(); }
            awaitClosed(server);
        }
    }

    @Test void resumesTheSameDirectoryAfterConnectionDropsBeforeDelete() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer()) {
            for (int i = 0; i < 20; i++) server.file(String.format("/logs/log_%02d.txt", i));
            server.inject("/logs/log_08.txt", LocalFtpServer.Failure.DROP_BEFORE_DELETE, 1);
            FtpConnectionManager manager = connected(server);
            try {
                FtpFileDeleter deleter = new FtpFileDeleter(manager, true);
                assertTrue(deleter.clearDirectory("/logs", true), deleter.getFailures().toString());
                assertEquals(20, deleter.getDeletedFilesCount());
                assertEquals(0, server.fileCount());
                assertEquals(2, server.attempts("/logs/log_08.txt"));
                assertEquals(1, server.attempts("/logs/log_00.txt"));
                assertEquals(1, server.successfulDeletes("/logs/log_08.txt"));
                assertEquals(2, server.sessions());
            } finally { manager.disconnect(); }
        }
    }

    @Test void verifiesDeletionWhoseReplyWasLostWithoutDeletingOrCountingItTwice() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer()) {
            server.file("/logs/a.log");
            server.file("/logs/b.log");
            server.inject("/logs/a.log", LocalFtpServer.Failure.DROP_AFTER_DELETE, 1);
            FtpConnectionManager manager = connected(server);
            try {
                FtpFileDeleter deleter = new FtpFileDeleter(manager, true);
                assertTrue(deleter.clearDirectory("/logs", true), deleter.getFailures().toString());
                assertEquals(2, deleter.getDeletedFilesCount());
                assertEquals(1, server.attempts("/logs/a.log"));
                assertEquals(1, server.successfulDeletes("/logs/a.log"));
                assertFalse(server.exists("/logs/b.log"));
                assertEquals(2, server.sessions());
            } finally { manager.disconnect(); }
        }
    }

    @Test void interruptedListingIsRetriedWithoutAcceptingAPartialDirectorySnapshot() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer()) {
            for (int i = 0; i < 30; i++) server.file("/logs/log_" + i + ".txt");
            server.inject("/logs", LocalFtpServer.Failure.DROP_DURING_LIST, 1);
            FtpConnectionManager manager = connected(server);
            try {
                FtpFileDeleter deleter = new FtpFileDeleter(manager, true);
                assertTrue(deleter.clearDirectory("/logs", true), deleter.getFailures().toString());
                assertEquals(30, deleter.getDeletedFilesCount());
                assertEquals(0, server.fileCount());
                assertEquals(2, server.sessions());
            } finally { manager.disconnect(); }
        }
    }

    @Test void controlReadTimeoutReconnectsAndVerifiesTheUnacknowledgedDelete() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer()) {
            server.file("/logs/a.log");
            server.file("/logs/b.log");
            server.inject("/logs/a.log", LocalFtpServer.Failure.SILENT_AFTER_DELETE, 1);
            FtpConnectionManager manager = connected(server);
            try {
                FtpFileDeleter deleter = new FtpFileDeleter(manager, true);
                assertTimeout(Duration.ofSeconds(6), () -> assertTrue(deleter.clearDirectory("/logs", true), deleter.getFailures().toString()));
                assertEquals(2, deleter.getDeletedFilesCount());
                assertEquals(1, server.attempts("/logs/a.log"));
                assertEquals(2, server.sessions());
            } finally { manager.disconnect(); }
            awaitClosed(server);
        }
    }

    @Test void aTemporaryFtpFailureHasABoundedRetryAndCanComplete() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer()) {
            server.file("/logs/a.log");
            server.inject("/logs/a.log", LocalFtpServer.Failure.TEMPORARY, 1);
            FtpConnectionManager manager = connected(server);
            try {
                FtpFileDeleter deleter = new FtpFileDeleter(manager, true);
                assertTrue(deleter.clearDirectory("/logs", true), deleter.getFailures().toString());
                assertEquals(1, deleter.getDeletedFilesCount());
                assertTrue(server.attempts("/logs/a.log") <= 3);
                assertFalse(server.exists("/logs/a.log"));
            } finally { manager.disconnect(); }
        }
    }

    @Test void exhaustedCommunicationRetriesReportTheRemainingFileAndDoNotLoop() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer()) {
            server.file("/logs/a.log");
            server.file("/logs/b.log");
            server.inject("/logs/a.log", LocalFtpServer.Failure.DROP_BEFORE_DELETE, 1000);
            FtpConnectionManager manager = connected(server);
            try {
                FtpFileDeleter deleter = new FtpFileDeleter(manager, true);
                assertTimeout(Duration.ofSeconds(6), () -> assertFalse(deleter.clearDirectory("/logs", true)));
                assertTrue(server.exists("/logs/a.log"));
                assertFalse(deleter.getFailures().isEmpty());
                assertTrue(deleter.getFailures().keySet().stream().anyMatch(path -> path.contains("a.log")), deleter.getFailures().toString());
                assertTrue(server.attempts("/logs/a.log") <= 3, "Operation must use the configured retry bound");
                assertEquals(0, server.successfulDeletes("/logs/a.log"));
            } finally { manager.disconnect(); }
        }
    }

    @Test void permanentPermissionFailureIsReportedAndOtherFilesStillRun() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer()) {
            server.file("/logs/a.log");
            server.file("/logs/b.log");
            server.inject("/logs/a.log", LocalFtpServer.Failure.DENIED, 1000);
            FtpConnectionManager manager = connected(server);
            try {
                FtpFileDeleter deleter = new FtpFileDeleter(manager, true);
                assertFalse(deleter.clearDirectory("/logs", true));
                assertTrue(server.exists("/logs/a.log"));
                assertFalse(server.exists("/logs/b.log"));
                assertEquals(1, deleter.getDeletedFilesCount());
                assertFalse(deleter.getFailures().isEmpty());
                assertEquals(1, server.sessions(), "Permanent permission failure must not trigger login retries");
                assertEquals(1, server.attempts("/logs/a.log"));
            } finally { manager.disconnect(); }
        }
    }

    @Test void deniedDirectoryListingCannotBeMistakenForAnEmptyDirectory() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer()) {
            server.file("/logs/a.log");
            server.denyListing("/logs");
            FtpConnectionManager manager = connected(server);
            try {
                FtpFileDeleter deleter = new FtpFileDeleter(manager, true);
                assertFalse(deleter.clearDirectory("/logs", true));
                assertTrue(server.exists("/logs/a.log"));
                assertEquals(0, deleter.getDeletedFilesCount());
                assertFalse(deleter.getFailures().isEmpty());
                assertEquals(1, server.sessions());
            } finally { manager.disconnect(); }
        }
    }

    @Test void malformedNonemptyListingWith226CannotPublishBatchSuccess() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer()) {
            server.file("/logs/a.log");
            server.inject("/logs", LocalFtpServer.Failure.MALFORMED_LIST, 1);
            ConfigManager.AppConfig config = config(server);
            directoryTask(config, "/logs", true);
            DeletionTaskManager taskManager = new DeletionTaskManager(connection(server));
            try {
                BatchEvents events = new BatchEvents();
                taskManager.setProgressCallback(events);
                taskManager.setConfig(config);
                assertTrue(taskManager.startDeletion());
                DeletionTaskManager.BatchResult result = events.await();
                assertFalse(result.isSuccess(), "A 226 reply cannot make an unreadable listing an empty directory");
                assertFalse(result.getFailures().isEmpty());
                assertEquals(0, result.getFilesDeleted());
                assertEquals(0, events.legacySuccessEvents.get());
                assertTrue(server.exists("/logs/a.log"));
                assertEquals(0, server.totalDeleteAttempts());
                awaitClosed(server);
            } finally { taskManager.shutdown(); }
        }
    }

    @Test void malformedParentListingCannotTreatAnExistingSpecifiedFileAsMissing() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer()) {
            server.file("/logs/a.log");
            server.inject("/logs", LocalFtpServer.Failure.MALFORMED_LIST, 1);
            FtpConnectionManager manager = connected(server);
            try {
                FtpFileDeleter deleter = new FtpFileDeleter(manager, true);
                assertFalse(deleter.deleteSpecifiedFiles(List.of("/logs/a.log")));
                assertFalse(deleter.getFailures().isEmpty());
                assertTrue(server.exists("/logs/a.log"));
                assertEquals(0, deleter.getDeletedFilesCount());
            } finally { manager.disconnect(); }
        }
    }

    @Test void validEmptyListingsRetainBothOriginalDirectoryStructureModes() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer()) {
            server.directory("/keep");
            server.directory("/remove");
            FtpConnectionManager manager = connected(server);
            try {
                FtpFileDeleter deleter = new FtpFileDeleter(manager, true);
                assertTrue(deleter.clearDirectory("/keep", true), deleter.getFailures().toString());
                assertTrue(deleter.clearDirectory("/remove", false), deleter.getFailures().toString());
                assertTrue(server.exists("/keep"));
                assertFalse(server.exists("/remove"));
                assertEquals(0, deleter.getDeletedFilesCount());
                assertEquals(1, deleter.getDeletedDirsCount());
                assertTrue(deleter.getFailures().isEmpty());
                assertEquals(1, server.sessions());
            } finally { manager.disconnect(); }
        }
    }

    @Test void configuredMissingFilePolicyIsRespected() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer()) {
            server.directory("/logs");
            FtpConnectionManager manager = connected(server);
            try {
                FtpFileDeleter skipping = new FtpFileDeleter(manager, true);
                assertTrue(skipping.deleteSpecifiedFiles(List.of("/logs/absent.log")), skipping.getFailures().toString());
                assertEquals(0, skipping.getDeletedFilesCount());
                FtpFileDeleter strict = new FtpFileDeleter(manager, false);
                assertFalse(strict.deleteSpecifiedFiles(List.of("/logs/absent.log")));
                assertFalse(strict.getFailures().isEmpty());
                assertEquals(0, strict.getDeletedFilesCount());
                assertEquals(1, server.sessions());
            } finally { manager.disconnect(); }
        }
    }

    @Test void deletesEntireNestedTreeWhenStructureIsNotKept() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer()) {
            server.file("/logs/a.log");
            server.file("/logs/sub/b.log");
            server.directory("/logs/empty");
            FtpConnectionManager manager = connected(server);
            try {
                FtpFileDeleter deleter = new FtpFileDeleter(manager, true);
                assertTrue(deleter.clearDirectory("/logs", false), deleter.getFailures().toString());
                assertFalse(server.exists("/logs"));
                assertEquals(2, deleter.getDeletedFilesCount());
                assertEquals(3, deleter.getDeletedDirsCount());
                assertEquals(1, server.successfulDeletes("/logs/sub"));
                assertEquals(1, server.successfulDeletes("/logs/empty"));
                assertEquals(1, server.successfulDeletes("/logs"));
            } finally { manager.disconnect(); }
        }
    }

    @Test void overlappingDirectoryAndSpecifiedFileTasksNeverRepeatConfirmedDeletes() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer()) {
            server.file("/logs/a.log");
            FtpConnectionManager manager = connected(server);
            try {
                FtpFileDeleter deleter = new FtpFileDeleter(manager, false);
                assertTrue(deleter.clearDirectory("/logs", true), deleter.getFailures().toString());
                assertTrue(deleter.deleteSpecifiedFiles(List.of("/logs/a.log", "/logs/a.log")), deleter.getFailures().toString());
                assertEquals(1, deleter.getDeletedFilesCount());
                assertEquals(1, server.attempts("/logs/a.log"));
            } finally { manager.disconnect(); }
        }
    }

    @Test void supplementsResidualFilesButStopsWhenTheDeviceKeepsGeneratingLogs() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer()) {
            server.directory("/logs");
            server.generateLogsOnEveryEmptyListing("/logs");
            FtpConnectionManager manager = connected(server);
            try {
                FtpFileDeleter deleter = new FtpFileDeleter(manager, true);
                assertTimeout(Duration.ofSeconds(6), () -> assertFalse(deleter.clearDirectory("/logs", true)));
                assertTrue(server.fileCount() > 0, "The last verification should expose the residual file");
                assertFalse(deleter.getFailures().isEmpty());
                assertTrue(server.totalDeleteAttempts() >= 2, "Residual files should receive a bounded supplementary pass");
                assertTrue(server.totalDeleteAttempts() <= 8, "A continuously growing directory must not loop indefinitely");
            } finally { manager.disconnect(); }
        }
    }

    @Test void supplementalSweepDeletesAFinitelyGeneratedResidualFile() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer()) {
            server.directory("/logs");
            server.generateLogsOnEmptyListing("/logs", 2);
            FtpConnectionManager manager = connected(server);
            try {
                FtpFileDeleter deleter = new FtpFileDeleter(manager, true);
                assertTrue(deleter.clearDirectory("/logs", true), deleter.getFailures().toString());
                assertEquals(2, deleter.getDeletedFilesCount());
                assertEquals(0, server.fileCount());
                assertTrue(deleter.getFailures().isEmpty());
                assertEquals(1, server.sessions());
            } finally { manager.disconnect(); }
        }
    }

    @Test void regeneratedSameNameIsDeletedAgainButItsPathIsNotCountedTwice() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer()) {
            server.file("/logs/a.log");
            server.recreateAfterDelete("/logs/a.log", 1);
            FtpConnectionManager manager = connected(server);
            try {
                FtpFileDeleter deleter = new FtpFileDeleter(manager, true);
                assertTrue(deleter.clearDirectory("/logs", true), deleter.getFailures().toString());
                assertEquals(1, deleter.getDeletedFilesCount());
                assertEquals(2, server.successfulDeletes("/logs/a.log"));
                assertFalse(server.exists("/logs/a.log"));
                assertTrue(deleter.getFailures().isEmpty());
            } finally { manager.disconnect(); }
        }
    }

    @Test void aContinuouslyRegeneratedSameNameStopsAtTheConfiguredSweepLimit() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer()) {
            server.file("/logs/a.log");
            server.recreateAfterDelete("/logs/a.log", 1000);
            FtpConnectionManager manager = connected(server);
            try {
                FtpFileDeleter deleter = new FtpFileDeleter(manager, true);
                assertFalse(deleter.clearDirectory("/logs", true));
                assertEquals(1, deleter.getDeletedFilesCount());
                assertEquals(3, server.attempts("/logs/a.log"));
                assertTrue(server.exists("/logs/a.log"));
                assertTrue(deleter.getFailures().containsKey("/logs/a.log"));
            } finally { manager.disconnect(); }
        }
    }

    @Test void logPrefixRuleKeepsNonLogsAndDoesNotRecurse() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer()) {
            server.file("/data/log_a.txt");
            server.file("/data/LOG_B.txt");
            server.file("/data/keep.txt");
            server.file("/data/sub/log_nested.txt");
            FtpConnectionManager manager = connected(server);
            try {
                FtpFileDeleter deleter = new FtpFileDeleter(manager, true);
                assertTrue(deleter.deleteLogFiles("/data"), deleter.getFailures().toString());
                assertFalse(server.exists("/data/log_a.txt"));
                assertFalse(server.exists("/data/LOG_B.txt"));
                assertTrue(server.exists("/data/keep.txt"));
                assertTrue(server.exists("/data/sub/log_nested.txt"));
                assertEquals(2, deleter.getDeletedFilesCount());
            } finally { manager.disconnect(); }
        }
    }

    @Test void taskQueueUsesOneBackgroundWorkerAndOneSessionForTheWholeBatch() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer()) {
            server.file("/logs/a.log");
            server.file("/logs/sub/b.log");
            server.file("/specified/c.log");
            server.file("/app/data/log_must_not_be_implicitly_scheduled.txt");
            ConfigManager.AppConfig config = config(server);
            directoryTask(config, "/logs", true);
            config.deletionTargets.deleteFiles.add("/specified/c.log");
            TrackingConnection manager = new TrackingConnection();
            DeletionTaskManager taskManager = new DeletionTaskManager(manager);
            try {
                BatchEvents events = new BatchEvents();
                taskManager.setProgressCallback(events);
                taskManager.setConfig(config);
                SwingUtilities.invokeAndWait(() -> assertTrue(taskManager.startDeletion()));
                DeletionTaskManager.BatchResult result = events.await();
                assertTrue(result.isSuccess(), result.getFailures().toString());
                assertEquals(2, result.getTotalTasks());
                assertEquals(2, result.getCompletedTasks());
                assertEquals(0, result.getUncompletedTasks());
                assertEquals(3, result.getFilesDeleted());
                assertEquals(0, result.getDirsDeleted());
                assertEquals(3, events.fileEvents.get());
                assertEquals(1, events.workerNames.size());
                assertFalse(events.edtNetworkWork.get());
                assertFalse(manager.edtNetworkWork.get());
                assertEquals(1, manager.networkThreads.size());
                assertEquals(1, server.sessions());
                assertEquals(1, server.maxSessions());
                assertTrue(server.exists("/app/data/log_must_not_be_implicitly_scheduled.txt"));
                awaitClosed(server);
            } finally { taskManager.shutdown(); }
        }
    }

    @Test void batchReportsFailureAndStillPreservesLaterQueuedTasks() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer()) {
            server.file("/logs/denied.log");
            server.file("/specified/later.log");
            server.inject("/logs/denied.log", LocalFtpServer.Failure.DENIED, 1000);
            ConfigManager.AppConfig config = config(server);
            directoryTask(config, "/logs", true);
            config.deletionTargets.deleteFiles.add("/specified/later.log");
            DeletionTaskManager taskManager = new DeletionTaskManager(connection(server));
            try {
                BatchEvents events = new BatchEvents();
                taskManager.setProgressCallback(events);
                taskManager.setConfig(config);
                assertTrue(taskManager.startDeletion());
                DeletionTaskManager.BatchResult result = events.await();
                assertFalse(result.isSuccess());
                assertTrue(result.getFailedTasks() > 0);
                assertFalse(result.getFailures().isEmpty());
                assertTrue(server.exists("/logs/denied.log"));
                assertFalse(server.exists("/specified/later.log"));
                assertFalse(result.getFailures().containsKey("/specified/later.log"), "A successfully verified later task must not be marked unfinished");
                assertEquals(1, result.getFilesDeleted());
                assertEquals(0, events.legacySuccessEvents.get(), "A failed batch must not publish all-tasks-success");
                assertEquals(1, server.sessions());
                awaitClosed(server);
            } finally { taskManager.shutdown(); }
        }
    }

    @Test void aSingleBatchAutomaticallyResumesAndFinishesLaterQueuedTasks() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer()) {
            server.file("/logs/a.log");
            server.file("/specified/later.log");
            server.inject("/logs/a.log", LocalFtpServer.Failure.DROP_AFTER_DELETE, 1);
            ConfigManager.AppConfig config = config(server);
            directoryTask(config, "/logs", true);
            config.deletionTargets.deleteFiles.add("/specified/later.log");
            DeletionTaskManager taskManager = new DeletionTaskManager(connection(server));
            try {
                BatchEvents events = new BatchEvents();
                taskManager.setProgressCallback(events);
                taskManager.setConfig(config);
                assertTrue(taskManager.startDeletion());
                DeletionTaskManager.BatchResult result = events.await();
                assertTrue(result.isSuccess(), result.getFailures().toString());
                assertEquals(2, result.getFilesDeleted());
                assertEquals(1, server.attempts("/logs/a.log"));
                assertFalse(server.exists("/specified/later.log"));
                assertEquals(2, server.sessions());
                awaitClosed(server);
            } finally { taskManager.shutdown(); }
        }
    }

    @Test void failedReconnectLimitPreservesAnExplicitRecordOfUnexecutedTasks() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer()) {
            server.file("/logs/a.log");
            server.file("/specified/later.log");
            server.file("/later-directory/untouched.log");
            server.inject("/logs/a.log", LocalFtpServer.Failure.DROP_BEFORE_DELETE, 1000);
            ConfigManager.AppConfig config = config(server);
            directoryTask(config, "/logs", true);
            directoryTask(config, "/later-directory", true);
            config.deletionTargets.deleteFiles.add("/specified/later.log");
            DeletionTaskManager taskManager = new DeletionTaskManager(connection(server));
            try {
                BatchEvents events = new BatchEvents();
                taskManager.setProgressCallback(events);
                taskManager.setConfig(config);
                assertTrue(taskManager.startDeletion());
                DeletionTaskManager.BatchResult result = events.await();
                assertFalse(result.isSuccess());
                assertTrue(result.isConnectionFailed());
                assertEquals(2, result.getUncompletedTasks());
                assertEquals(0, result.getFilesDeleted());
                assertFalse(result.getFailures().isEmpty());
                assertTrue(result.getFailures().containsKey("/logs"));
                assertTrue(result.getFailures().containsKey("/later-directory"));
                assertTrue(result.getFailures().containsKey("/specified/later.log"));
                assertTrue(server.exists("/later-directory/untouched.log"));
                assertTrue(server.exists("/specified/later.log"));
                assertEquals(0, events.legacySuccessEvents.get());
                awaitClosed(server);
            } finally { taskManager.shutdown(); }
        }
    }

    @Test void initialConnectionFailureReportsTheReasonAndEveryUnstartedConfiguredTarget() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer()) {
            server.rejectLogin();
            ConfigManager.AppConfig config = config(server);
            directoryTask(config, "/logs", true);
            directoryTask(config, "/later-directory", false);
            config.deletionTargets.deleteFiles.add("/specified/a.log");
            config.deletionTargets.deleteFiles.add("/specified/b.log");
            DeletionTaskManager taskManager = new DeletionTaskManager(connection(server));
            try {
                BatchEvents events = new BatchEvents();
                taskManager.setProgressCallback(events);
                taskManager.setConfig(config);
                assertTrue(taskManager.startDeletion());
                DeletionTaskManager.BatchResult result = events.await();
                assertFalse(result.isSuccess());
                assertTrue(result.isConnectionFailed());
                assertEquals(3, result.getUncompletedTasks());
                assertEquals(0, result.getCompletedTasks());
                assertEquals(0, result.getFilesDeleted());
                assertTrue(result.getFailures().get("FTP连接").contains("530"));
                for (String path : List.of("/logs", "/later-directory", "/specified/a.log", "/specified/b.log")) {
                    assertTrue(result.getFailures().containsKey(path), "Unstarted target omitted from result: " + path);
                }
                assertEquals(1, server.sessions());
                assertEquals(0, server.totalDeleteAttempts());
                awaitClosed(server);
            } finally { taskManager.shutdown(); }
        }
    }

    @Test void shutdownIsNonblockingForSwingAndReleasesAnInterruptedSession() throws Exception {
        try (LocalFtpServer server = new LocalFtpServer()) {
            server.file("/logs/a.log");
            server.inject("/logs/a.log", LocalFtpServer.Failure.SILENT_AFTER_DELETE, 1);
            ConfigManager.AppConfig config = config(server);
            directoryTask(config, "/logs", true);
            DeletionTaskManager taskManager = new DeletionTaskManager(connection(server));
            try {
                BatchEvents events = new BatchEvents();
                taskManager.setProgressCallback(events);
                taskManager.setConfig(config);
                assertTrue(taskManager.startDeletion());
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
                while (server.successfulDeletes("/logs/a.log") == 0 && System.nanoTime() < deadline) Thread.sleep(10);
                assertEquals(1, server.successfulDeletes("/logs/a.log"));
                SwingUtilities.invokeAndWait(() -> assertTimeout(Duration.ofMillis(200), taskManager::shutdown));
                assertTrue(taskManager.awaitTermination(5, TimeUnit.SECONDS));
                DeletionTaskManager.BatchResult result = events.await();
                assertTrue(result.isCancelled());
                assertFalse(result.isSuccess());
                awaitClosed(server);
            } finally { taskManager.shutdown(); }
        }
    }

    private static ConfigManager.AppConfig config(LocalFtpServer server) {
        ConfigManager.AppConfig config = new ConfigManager.AppConfig();
        config.ftpConnection = new ConfigManager.AppConfig.FtpConfig();
        config.ftpConnection.host = server.host();
        config.ftpConnection.port = server.port();
        config.ftpConnection.username = "test";
        config.ftpConnection.password = "test";
        config.ftpConnection.connectTimeout = 1;
        config.ftpConnection.dataTimeout = 1;
        config.ftpConnection.retryAttempts = 3;
        config.ftpConnection.retryDelay = 0;
        config.deletionTargets = new ConfigManager.AppConfig.DeletionTargets();
        config.deletionTargets.skipNonExistent = true;
        return config;
    }

    private static void directoryTask(ConfigManager.AppConfig config, String path, boolean keepStructure) {
        ConfigManager.AppConfig.DirectoryConfig directory = new ConfigManager.AppConfig.DirectoryConfig();
        directory.path = path;
        directory.keepStructure = keepStructure;
        config.deletionTargets.clearDirectories.add(directory);
    }

    private static void awaitClosed(LocalFtpServer server) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (server.activeSessions() > 0 && System.nanoTime() < deadline) Thread.sleep(10);
        assertEquals(0, server.activeSessions(), "Control sessions must be released when the batch finishes");
    }

    private static class FileEvents implements FtpFileDeleter.DeletionProgressCallback {
        @Override public void onFileDeleted(String path) { }
        @Override public void onDirectoryDeleted(String path) { }
        @Override public void onError(String path, String error) { }
        @Override public void onProgressUpdate(long files, long directories) { }
    }

    private static class BatchEvents implements DeletionTaskManager.ProgressCallback {
        private final CountDownLatch done = new CountDownLatch(1);
        private final AtomicReference<DeletionTaskManager.BatchResult> result = new AtomicReference<>();
        final AtomicInteger fileEvents = new AtomicInteger();
        final AtomicInteger legacySuccessEvents = new AtomicInteger();
        final AtomicBoolean edtNetworkWork = new AtomicBoolean();
        final Set<String> workerNames = ConcurrentHashMap.newKeySet();
        @Override public void onTaskStarted(String name) {
            workerNames.add(Thread.currentThread().getName());
            if (SwingUtilities.isEventDispatchThread()) edtNetworkWork.set(true);
        }
        @Override public void onTaskCompleted(String name, boolean success) { }
        @Override public void onFileDeleted(String path) { fileEvents.incrementAndGet(); }
        @Override public void onDirectoryDeleted(String path) { }
        @Override public void onError(String name, String error) { }
        @Override public void onProgressUpdate(int completed, int total, long files, long directories) { }
        @Override public void onAllTasksCompleted() { legacySuccessEvents.incrementAndGet(); }
        @Override public void onConnectionLost() { }
        @Override public void onFileSkipped(String path, String reason) { }
        @Override public void onBatchCompleted(DeletionTaskManager.BatchResult value) { result.set(value); done.countDown(); }
        DeletionTaskManager.BatchResult await() throws InterruptedException {
            assertTrue(done.await(15, TimeUnit.SECONDS), "Deletion batch did not complete");
            return result.get();
        }
    }

    private static class TrackingConnection extends FtpConnectionManager {
        final AtomicBoolean edtNetworkWork = new AtomicBoolean();
        final Set<String> networkThreads = ConcurrentHashMap.newKeySet();
        private void recordNetworkOperation() {
            if (SwingUtilities.isEventDispatchThread()) edtNetworkWork.set(true);
            networkThreads.add(Thread.currentThread().getName());
        }
        @Override public boolean connect() { recordNetworkOperation(); return super.connect(); }
        @Override public void disconnect() { recordNetworkOperation(); super.disconnect(); }
        @Override public org.apache.commons.net.ftp.FTPClient getFtpClient() { recordNetworkOperation(); return super.getFtpClient(); }
    }

    private static class ConnectionEvents implements FtpConnectionManager.ConnectionProgressCallback {
        @Override public void onConnectionAttempt(int attempt, int maxAttempts) { }
        @Override public void onConnectionFailed(int attempt, String error) { }
        @Override public void onConnectionSuccess() { }
    }

    private static class LogCapture implements LogManager.LogListener, AutoCloseable {
        final List<String> messages = new CopyOnWriteArrayList<>();
        LogCapture() throws Exception { flush(); LogManager.getInstance().addListener(this); }
        void flush() throws Exception { SwingUtilities.invokeAndWait(() -> { }); }
        @Override public void onLog(String message, LogManager.LogLevel level) { messages.add(message); }
        @Override public void onProgress(int current, int total, String taskName) { }
        @Override public void onFileDeleted(String path) { }
        @Override public void onDirectoryDeleted(String path) { }
        @Override public void onStatsUpdate(long files, long directories) { }
        @Override public void close() throws Exception { flush(); LogManager.getInstance().removeListener(this); }
    }
}
