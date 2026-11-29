package com.yungotec;

import org.apache.commons.net.MalformedServerReplyException;
import org.apache.commons.net.ftp.FTPClient;

import java.io.BufferedReader;
import java.io.IOException;
import java.util.regex.Pattern;

/**
 * 只过滤 A35 控制通道中的两条已知诊断行，响应码仍由 Commons Net 解析。
 */
public class A35FtpClient extends FTPClient {
    // Only the two known diagnostics, with paired ASCII quotes and horizontal
    // spacing variants. Do not normalize or suppress any other reply text.
    private static final Pattern KNOWN_DIAGNOSTIC = Pattern.compile(
            "[ \\t]*##[ \\t]*Error[ \\t]*:[ \\t]*(['\"])(?:updapp|updall)\\1[ \\t]+not[ \\t]+defined[ \\t]*");

    @Override
    public int getReply() throws IOException {
        // FTP._connectAction_ 在读取欢迎响应前也会调用本方法。
        if (_controlInput_ != null && !(_controlInput_ instanceof A35ControlReader)) {
            _controlInput_ = new A35ControlReader(_controlInput_);
        }
        return super.getReply();
    }

    private static final class A35ControlReader extends BufferedReader {
        private final BufferedReader delegate;

        private A35ControlReader(BufferedReader delegate) {
            super(delegate);
            this.delegate = delegate;
        }

        @Override
        public String readLine() throws IOException {
            int skipped = 0;
            String line;
            while ((line = delegate.readLine()) != null) {
                if (!KNOWN_DIAGNOSTIC.matcher(line).matches()) {
                    return line;
                }
                // 防止装置不断输出诊断文本、始终没有标准响应而无限等待。
                if (++skipped > 16) {
                    throw new MalformedServerReplyException("A35 diagnostics were not followed by an FTP reply");
                }
            }
            return null;
        }
    }
}
