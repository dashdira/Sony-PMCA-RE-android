package org.openmemories.pmca.installer;

import org.json.JSONObject;
import org.openmemories.pmca.marketserver.LocalMarketServer;
import org.openmemories.pmca.marketserver.MiniTlsServer;
import org.openmemories.pmca.usb.SonyUsb;
import org.openmemories.pmca.util.ByteUtil;
import org.openmemories.pmca.xpd.XpdCodec;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

public final class AppInstaller {
    private static final int MAX_SSL_SEND_CHUNK = 16384;

    public static final class Status {
        public final int code;
        public final String message;
        public final int percent;
        public final int totalSize;

        public Status(int code, String message, int percent, int totalSize) {
            this.code = code;
            this.message = message;
            this.percent = percent;
            this.totalSize = totalSize;
        }
    }

    public static final class Result {
        public final int code;
        public final String message;

        public Result(int code, String message) {
            this.code = code;
            this.message = message;
        }
    }

    public interface StatusCallback {
        void onStatus(Status status);
    }

    private AppInstaller() {}

    public static Result install(SonyUsb.SonyAppInstallCamera dev, LocalMarketServer marketServer,
                                 byte[] xpdData, StatusCallback statusCb) throws Exception {
        dev.emptyBuffer();
        dev.sendInit();

        byte[] req = ByteUtil.concat(
                ("POST /task/start REST/1.0\r\nContent-type: " + XpdCodec.MIME_TYPE + "\r\n\r\n")
                        .getBytes(StandardCharsets.ISO_8859_1),
                xpdData
        );
        byte[] respBytes = dev.sendRequest(req);
        HttpPart resp = parseHttp(respBytes);
        Result startRes = parseResult(resp.data);
        if (startRes.code != 0) {
            throw new IllegalStateException("Response error " + startRes.code + ": " + startRes.message);
        }

        int activeConnectionId = 0;
        MiniTlsServer.Session tlsSession = null;

        while (true) {
            if (Thread.currentThread().isInterrupted()) {
                throw new InterruptedException("Installation cancelled");
            }

            if (tlsSession != null) {
                byte[] out = tlsSession.drainServerBytes();
                if (out.length > 0) {
                    int off = 0;
                    while (off < out.length) {
                        int len = Math.min(MAX_SSL_SEND_CHUNK, out.length - off);
                        dev.sendSslData(activeConnectionId, ByteUtil.slice(out, off, off + len));
                        off += len;
                    }
                }
                if (tlsSession.isClosed()) {
                    dev.sendSslEnd(activeConnectionId);
                    tlsSession = null;
                }
            }

            SonyUsb.SonyAppInstallCamera.Message message = dev.receive();
            if (message == null) {
                continue;
            }

            if (message instanceof SonyUsb.SonyAppInstallCamera.SslStartMessage) {
                SonyUsb.SonyAppInstallCamera.SslStartMessage s = (SonyUsb.SonyAppInstallCamera.SslStartMessage) message;
                activeConnectionId = s.connectionId;
                tlsSession = marketServer.newSession();
            } else if (message instanceof SonyUsb.SonyAppInstallCamera.SslSendDataMessage && tlsSession != null) {
                SonyUsb.SonyAppInstallCamera.SslSendDataMessage s = (SonyUsb.SonyAppInstallCamera.SslSendDataMessage) message;
                if (s.connectionId == activeConnectionId) {
                    tlsSession.feedClientBytes(s.data);
                    byte[] out = tlsSession.drainServerBytes();
                    if (out.length > 0) {
                        int off = 0;
                        while (off < out.length) {
                            int len = Math.min(MAX_SSL_SEND_CHUNK, out.length - off);
                            dev.sendSslData(activeConnectionId, ByteUtil.slice(out, off, off + len));
                            off += len;
                        }
                    }
                }
            } else if (message instanceof SonyUsb.SonyAppInstallCamera.SslEndMessage && tlsSession != null) {
                SonyUsb.SonyAppInstallCamera.SslEndMessage s = (SonyUsb.SonyAppInstallCamera.SslEndMessage) message;
                if (s.connectionId == activeConnectionId) {
                    tlsSession.close();
                    tlsSession = null;
                }
            } else if (message instanceof SonyUsb.SonyAppInstallCamera.RequestMessage) {
                SonyUsb.SonyAppInstallCamera.RequestMessage r = (SonyUsb.SonyAppInstallCamera.RequestMessage) message;
                HttpPart request = parseHttp(r.data);
                String[] parts = request.firstLine.split(" ", 3);
                String url = parts.length > 1 ? parts[1] : "";
                if ("/task/progress".equals(url)) {
                    if (statusCb != null) {
                        statusCb.onStatus(parseStatus(request.data));
                    }
                } else if ("/task/complete".equals(url)) {
                    Result finalRes = parseResult(request.data);
                    dev.sendEnd();
                    return finalRes;
                } else {
                    throw new IllegalStateException("Unknown message url: " + url);
                }
            } else {
                throw new IllegalStateException("Unknown message: " + message.getClass().getSimpleName());
            }
        }
    }

    private static final class HttpPart {
        final String firstLine;
        final Map<String, String> headers;
        final byte[] data;

        HttpPart(String firstLine, Map<String, String> headers, byte[] data) {
            this.firstLine = firstLine;
            this.headers = headers;
            this.data = data;
        }
    }

    private static HttpPart parseHttp(byte[] raw) {
        byte[] sep = "\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1);
        int idx = -1;
        outer:
        for (int i = 0; i <= raw.length - sep.length; i++) {
            for (int j = 0; j < sep.length; j++) {
                if (raw[i + j] != sep[j]) continue outer;
            }
            idx = i;
            break;
        }
        byte[] headerBytes = idx >= 0 ? ByteUtil.slice(raw, 0, idx) : raw;
        byte[] bodyBytes = idx >= 0 ? ByteUtil.slice(raw, idx + 4, raw.length) : new byte[0];

        String[] lines = new String(headerBytes, StandardCharsets.ISO_8859_1).split("\\r\\n");
        String firstLine = lines.length > 0 ? lines[0] : "";
        Map<String, String> headers = new HashMap<>();
        for (int i = 1; i < lines.length; i++) {
            int c = lines[i].indexOf(": ");
            if (c > 0) {
                headers.put(lines[i].substring(0, c), lines[i].substring(c + 2));
            }
        }
        return new HttpPart(firstLine, headers, bodyBytes);
    }

    private static Result parseResult(byte[] data) throws Exception {
        JSONObject obj = new JSONObject(new String(data, StandardCharsets.ISO_8859_1));
        return new Result(obj.getInt("resultCode"), obj.optString("message", ""));
    }

    private static Status parseStatus(byte[] data) throws Exception {
        JSONObject obj = new JSONObject(new String(data, StandardCharsets.ISO_8859_1));
        return new Status(
                obj.optInt("status", 0),
                obj.optString("status text", ""),
                obj.optInt("percent", 0),
                obj.optInt("total size", 0)
        );
    }
}
