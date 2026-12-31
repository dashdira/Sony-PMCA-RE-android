package org.openmemories.pmca.marketserver;

import org.json.JSONArray;
import org.json.JSONObject;
import org.openmemories.pmca.spk.SpkCodec;
import org.openmemories.pmca.xpd.XpdCodec;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

public final class LocalMarketServer {
    public static final String BASE_URL = "https://www.playmemoriescameraapps.com/";
    public static final String JSON_MIME_TYPE = SpkCodec.MIME_TYPE;

    private final MiniTlsServer.ServerIdentity identity;
    private final String localUrl = "https://127.0.0.1/";
    private byte[] apkData;
    private JSONObject result;

    public LocalMarketServer(MiniTlsServer.ServerIdentity identity) {
        this.identity = identity;
    }

    public void setApk(byte[] apkData) {
        this.apkData = apkData;
    }

    public byte[] getXpd() {
        Map<String, String> items = new LinkedHashMap<>();
        items.put("TCD", BASE_URL);
        items.put("TKN", "0");
        items.put("CIC", XpdCodec.calculateChecksum(BASE_URL.getBytes(StandardCharsets.ISO_8859_1)));
        return XpdCodec.dump(items);
    }

    public JSONObject getResult() {
        if (result == null) {
            throw new IllegalStateException("Task was not completed");
        }
        return result;
    }

    public MiniTlsServer.Session newSession() {
        final ByteArrayOutputStream httpBuf = new ByteArrayOutputStream();
        return new MiniTlsServer.Session(identity, (session, plaintext) -> {
            try {
                httpBuf.write(plaintext);
                byte[] buf = httpBuf.toByteArray();
                int headerEnd = indexOf(buf, "\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                if (headerEnd < 0) return;

                String headerStr = new String(buf, 0, headerEnd, StandardCharsets.ISO_8859_1);
                String[] lines = headerStr.split("\\r\\n");
                String[] reqLine = lines[0].split(" ", 3);
                String method = reqLine[0];
                int contentLength = 0;
                for (int i = 1; i < lines.length; i++) {
                    int colon = lines[i].indexOf(':');
                    if (colon > 0) {
                        String key = lines[i].substring(0, colon).trim().toLowerCase();
                        String val = lines[i].substring(colon + 1).trim();
                        if ("content-length".equals(key)) {
                            contentLength = Integer.parseInt(val);
                        }
                    }
                }

                int bodyStart = headerEnd + 4;
                if (buf.length < bodyStart + contentLength) {
                    return; // Wait for full HTTP body
                }

                byte[] body = new byte[contentLength];
                System.arraycopy(buf, bodyStart, body, 0, contentLength);
                int consumed = bodyStart + contentLength;
                httpBuf.reset();
                if (consumed < buf.length) {
                    httpBuf.write(buf, consumed, buf.length - consumed);
                }

                byte[] responseBytes;
                if ("POST".equalsIgnoreCase(method)) {
                    String jsonText = new String(body, StandardCharsets.ISO_8859_1);
                    String responseJson;
                    if (result == null && apkData != null) {
                        responseJson = getJsonInstallResponse("app", localUrl);
                    } else {
                        responseJson = getJsonResponse();
                    }
                    result = new JSONObject(jsonText);
                    responseBytes = buildHttpResponse(JSON_MIME_TYPE,
                            responseJson.getBytes(StandardCharsets.ISO_8859_1), null);
                } else if ("GET".equalsIgnoreCase(method)) {
                    byte[] spkBytes = SpkCodec.dump(apkData != null ? apkData : new byte[0]);
                    responseBytes = buildHttpResponse(SpkCodec.MIME_TYPE, spkBytes, "app" + SpkCodec.EXTENSION);
                } else {
                    responseBytes = "HTTP/1.1 405 Method Not Allowed\r\nContent-Length: 0\r\n\r\n"
                            .getBytes(StandardCharsets.ISO_8859_1);
                }
                session.sendAppData(responseBytes);
            } catch (Exception e) {
                throw new RuntimeException("HTTP handling error", e);
            }
        });
    }

    public static String getJsonInstallResponse(String appName, String spkUrl) {
        try {
            JSONObject attr = new JSONObject()
                    .put("attrname", "appname")
                    .put("attrvalue", appName);
            JSONObject action = new JSONObject()
                    .put("command", "dlandinstall")
                    .put("args", spkUrl)
                    .put("attrs", new JSONArray().put(attr));
            return new JSONObject().put("actions", new JSONArray().put(action)).toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static String getJsonResponse() {
        try {
            return new JSONObject().put("actions", new JSONArray()).toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] buildHttpResponse(String mimeType, byte[] data, String filename) {
        StringBuilder sb = new StringBuilder();
        sb.append("HTTP/1.1 200 OK\r\n");
        sb.append("Connection: Keep-Alive\r\n");
        sb.append("Content-Type: ").append(mimeType).append("\r\n");
        sb.append("Content-Length: ").append(data.length).append("\r\n");
        if (filename != null) {
            sb.append("Content-Disposition: attachment;filename=\"").append(filename).append("\"\r\n");
        }
        sb.append("\r\n");
        byte[] head = sb.toString().getBytes(StandardCharsets.ISO_8859_1);
        byte[] full = new byte[head.length + data.length];
        System.arraycopy(head, 0, full, 0, head.length);
        System.arraycopy(data, 0, full, head.length, data.length);
        return full;
    }

    private static int indexOf(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) continue outer;
            }
            return i;
        }
        return -1;
    }
}
