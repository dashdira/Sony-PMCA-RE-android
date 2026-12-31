package org.openmemories.pmca.appstore;

import org.json.JSONArray;
import org.json.JSONObject;
import org.openmemories.pmca.util.ByteUtil;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class AppStoreClient {
    public static final String DEFAULT_USER = "ma1co";
    public static final String DEFAULT_REPO = "OpenMemories-AppList";

    public static final class AppEntry {
        public final String packageName;
        public final String name;
        public final String author;
        public final String desc;
        public final String homepage;
        public final String releaseType;
        public final String releaseUser;
        public final String releaseRepo;
        public final String releaseUrl;
        public final String releaseVersion;

        public AppEntry(String packageName, String name, String author, String desc, String homepage,
                        String releaseType, String releaseUser, String releaseRepo,
                        String releaseUrl, String releaseVersion) {
            this.packageName = packageName;
            this.name = name;
            this.author = author;
            this.desc = desc;
            this.homepage = homepage;
            this.releaseType = releaseType;
            this.releaseUser = releaseUser;
            this.releaseRepo = releaseRepo;
            this.releaseUrl = releaseUrl;
            this.releaseVersion = releaseVersion;
        }
    }

    public static final class ReleaseAsset {
        public final String version;
        public final String downloadUrl;

        public ReleaseAsset(String version, String downloadUrl) {
            this.version = version;
            this.downloadUrl = downloadUrl;
        }
    }

    private AppStoreClient() {}

    public static List<AppEntry> fetchAppList() throws IOException {
        String url = "https://raw.githubusercontent.com/" + DEFAULT_USER + "/" + DEFAULT_REPO + "/master/apps.yaml";
        String yaml = new String(httpGet(url), StandardCharsets.UTF_8);
        return parseAppsYaml(yaml);
    }

    public static List<AppEntry> parseAppsYaml(String yamlText) {
        List<AppEntry> apps = new ArrayList<>();
        String[] docs = yamlText.split("(?m)^---\\s*$");
        for (String doc : docs) {
            Map<String, String> flat = parseSimpleYamlDoc(doc);
            String pkg = flat.get("package");
            String name = flat.get("name");
            if (pkg != null && !pkg.isEmpty() && name != null && !name.isEmpty()) {
                apps.add(new AppEntry(
                        pkg,
                        name,
                        flat.getOrDefault("author", ""),
                        flat.getOrDefault("desc", ""),
                        flat.getOrDefault("homepage", ""),
                        flat.getOrDefault("release.type", ""),
                        flat.getOrDefault("release.user", ""),
                        flat.getOrDefault("release.repo", ""),
                        flat.getOrDefault("release.url", ""),
                        flat.getOrDefault("release.version", "")
                ));
            }
        }
        return apps;
    }

    static Map<String, String> parseSimpleYamlDoc(String doc) {
        Map<String, String> out = new LinkedHashMap<>();
        String currentSection = null;
        for (String rawLine : doc.split("\\r?\\n")) {
            String trimmed = rawLine.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
            int indent = 0;
            while (indent < rawLine.length() && rawLine.charAt(indent) == ' ') indent++;
            int colon = trimmed.indexOf(':');
            if (colon <= 0) continue;
            String key = trimmed.substring(0, colon).trim();
            String val = trimmed.substring(colon + 1).trim();
            val = unquote(val);
            if (indent == 0) {
                if (val.isEmpty()) {
                    currentSection = key;
                } else {
                    currentSection = null;
                    out.put(key, val);
                }
            } else if (currentSection != null) {
                out.put(currentSection + "." + key, val);
            }
        }
        return out;
    }

    private static String unquote(String s) {
        if (s.length() >= 2 && ((s.startsWith("'") && s.endsWith("'")) || (s.startsWith("\"") && s.endsWith("\"")))) {
            return s.substring(1, s.length() - 1);
        }
        return s;
    }

    public static ReleaseAsset resolveRelease(AppEntry app) throws Exception {
        if ("github".equals(app.releaseType) && !app.releaseUser.isEmpty() && !app.releaseRepo.isEmpty()) {
            String api = "https://api.github.com/repos/" + app.releaseUser + "/" + app.releaseRepo + "/releases";
            String json = new String(httpGet(api), StandardCharsets.UTF_8);
            JSONArray releases = new JSONArray(json);
            for (int i = 0; i < releases.length(); i++) {
                JSONObject rel = releases.getJSONObject(i);
                JSONArray assets = rel.optJSONArray("assets");
                if (assets == null) continue;
                for (int j = 0; j < assets.length(); j++) {
                    JSONObject asset = assets.getJSONObject(j);
                    if ("application/vnd.android.package-archive".equals(asset.optString("content_type"))) {
                        String ver = rel.optString("name");
                        if (ver.isEmpty()) ver = rel.optString("tag_name");
                        return new ReleaseAsset(ver, asset.getString("browser_download_url"));
                    }
                }
            }
            throw new IOException("No APK release found on GitHub for " + app.name);
        } else if ("yaml".equals(app.releaseType) && !app.releaseUrl.isEmpty()) {
            String yaml = new String(httpGet(app.releaseUrl), StandardCharsets.UTF_8);
            for (String doc : yaml.split("(?m)^---\\s*$")) {
                Map<String, String> m = parseSimpleYamlDoc(doc);
                if (m.containsKey("version") && m.containsKey("url")) {
                    return new ReleaseAsset(m.get("version"), m.get("url"));
                }
            }
            throw new IOException("No release entry found in YAML for " + app.name);
        } else if (!app.releaseUrl.isEmpty()) {
            return new ReleaseAsset(app.releaseVersion, app.releaseUrl);
        }
        throw new IOException("Unsupported release configuration for " + app.name);
    }

    public static byte[] downloadApk(AppEntry app) throws Exception {
        ReleaseAsset asset = resolveRelease(app);
        return httpGet(asset.downloadUrl);
    }

    public static byte[] httpGet(String urlStr) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(30000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "Sony-PMCA-Android/1.0");
        int code = conn.getResponseCode();
        if (code >= 300 && code < 400) {
            String loc = conn.getHeaderField("Location");
            conn.disconnect();
            if (loc != null) return httpGet(loc);
        }
        if (code < 200 || code >= 300) {
            throw new IOException("HTTP " + code + " fetching " + urlStr);
        }
        try (InputStream in = conn.getInputStream()) {
            return ByteUtil.readAll(in);
        } finally {
            conn.disconnect();
        }
    }
}
