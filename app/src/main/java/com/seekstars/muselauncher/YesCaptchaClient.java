package com.seekstars.muselauncher;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;

/**
 * YesCaptcha 客户端（纯 Java）：图片文字验证码 / reCAPTCHA v2。
 * 只产出识别结果，不落盘、不打印 clientKey 或答案。
 */
public final class YesCaptchaClient {

    public static final String DEFAULT_BASE = "https://api.yescaptcha.com";
    /** Muse UFAC reCAPTCHA v2 默认站点参数，可在设置里使用同一组默认值。 */
    public static final String DEFAULT_SITE_KEY = "6LdktRgnAAAAAFQ6icovYI2-masYLFjEFyzQzpix";
    public static final String DEFAULT_SITE_REFERER = "https://www.fbsbx.com/";

    private final String key;
    private final String base;
    private final String proxyUrl;
    private final int connectTimeoutMs;
    private final int readTimeoutMs;

    public YesCaptchaClient(String key, String base) {
        this(key, base, "", 15000, 30000);
    }

    public YesCaptchaClient(String key, String base, String proxyUrl) {
        this(key, base, proxyUrl, 15000, 30000);
    }

    public YesCaptchaClient(String key, String base, int connectTimeoutMs, int readTimeoutMs) {
        this(key, base, "", connectTimeoutMs, readTimeoutMs);
    }

    public YesCaptchaClient(String key, String base, String proxyUrl,
                            int connectTimeoutMs, int readTimeoutMs) {
        this.key = key == null ? "" : key.trim();
        String normalized = base == null ? "" : base.trim();
        if (normalized.isEmpty()) normalized = DEFAULT_BASE;
        this.base = normalized.replaceAll("/+$", "");
        this.proxyUrl = proxyUrl == null ? "" : proxyUrl.trim();
        this.connectTimeoutMs = Math.max(1000, connectTimeoutMs);
        this.readTimeoutMs = Math.max(1000, readTimeoutMs);
    }

    /** 图片文字/数字验证码（ImageToTextTask）。 */
    public String solveImage(byte[] imageBytes, String websiteUrl) throws IOException {
        if (key.isEmpty()) throw new IOException("YesCaptcha clientKey 未配置");
        if (imageBytes == null || imageBytes.length == 0) throw new IOException("验证码图片为空");
        JSONObject task = new JSONObject();
        try {
            task.put("type", "ImageToTextTask");
            task.put("body", Base64.getEncoder().encodeToString(imageBytes));
            if (websiteUrl != null && !websiteUrl.trim().isEmpty()) {
                task.put("websiteURL", websiteUrl.trim());
            }
        } catch (Exception e) {
            throw new IOException("构建 YesCaptcha 图片任务失败", e);
        }
        String taskId = createTask(task);
        return waitText(taskId, 90000L);
    }

    /** reCAPTCHA v2（NoCaptchaTaskProxyless）。 */
    public String solveRecaptcha(String websiteUrl, String websiteKey) throws IOException {
        if (key.isEmpty()) throw new IOException("YesCaptcha clientKey 未配置");
        if (websiteUrl == null || websiteUrl.trim().isEmpty()) throw new IOException("reCAPTCHA websiteURL 为空");
        if (websiteKey == null || websiteKey.trim().isEmpty()) throw new IOException("reCAPTCHA websiteKey 为空");
        JSONObject task = new JSONObject();
        try {
            task.put("type", "NoCaptchaTaskProxyless");
            task.put("websiteURL", websiteUrl.trim());
            task.put("websiteKey", websiteKey.trim());
        } catch (Exception e) {
            throw new IOException("构建 YesCaptcha reCAPTCHA 任务失败", e);
        }
        String taskId = createTask(task);
        return waitRecaptcha(taskId, 150000L);
    }

    private String createTask(JSONObject task) throws IOException {
        JSONObject body = new JSONObject();
        try {
            body.put("clientKey", key);
            body.put("task", task);
        } catch (Exception e) {
            throw new IOException("构建 YesCaptcha 请求失败", e);
        }
        JSONObject data = post("/createTask", body);
        String taskId = data.optString("taskId", "").trim();
        if (taskId.isEmpty()) throw new IOException("YesCaptcha createTask 未返回 taskId");
        return taskId;
    }

    private String waitText(String taskId, long timeoutMs) throws IOException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            JSONObject solution = result(taskId);
            if (solution != null) {
                String text = solution.optString("text", "").trim();
                if (!text.isEmpty()) return text;
                throw new IOException("YesCaptcha 图片任务缺少 solution.text");
            }
            sleep(1500L);
        }
        throw new IOException("YesCaptcha 图片任务超时");
    }

    private String waitRecaptcha(String taskId, long timeoutMs) throws IOException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            JSONObject solution = result(taskId);
            if (solution != null) {
                String token = solution.optString("gRecaptchaResponse", "").trim();
                if (!token.isEmpty()) return token;
                throw new IOException("YesCaptcha reCAPTCHA 任务缺少 token");
            }
            sleep(3000L);
        }
        throw new IOException("YesCaptcha reCAPTCHA 任务超时");
    }

    /** 未就绪返回 null；ready 返回 solution；错误抛 IOException。 */
    private JSONObject result(String taskId) throws IOException {
        JSONObject body = new JSONObject();
        try {
            body.put("clientKey", key);
            body.put("taskId", taskId);
        } catch (Exception e) {
            throw new IOException("构建 YesCaptcha 结果请求失败", e);
        }
        JSONObject data = post("/getTaskResult", body);
        String status = data.optString("status", "").toLowerCase(Locale.ROOT);
        if ("ready".equals(status)) {
            JSONObject solution = data.optJSONObject("solution");
            return solution == null ? new JSONObject() : solution;
        }
        return null;
    }

    private JSONObject post(String path, JSONObject body) throws IOException {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(base + path);
            MediaDownloadHelper.ProxySpec proxySpec = MediaDownloadHelper.parseProxy(proxyUrl);
            if (proxySpec != null) {
                Proxy proxy = new Proxy(proxySpec.type,
                        InetSocketAddress.createUnresolved(proxySpec.host, proxySpec.port));
                conn = (HttpURLConnection) url.openConnection(proxy);
                if (proxySpec.type == Proxy.Type.HTTP && proxySpec.user != null) {
                    String cred = proxySpec.user + ":" + proxySpec.pass;
                    conn.setRequestProperty("Proxy-Authorization", "Basic "
                            + Base64.getEncoder().encodeToString(
                                    cred.getBytes(StandardCharsets.UTF_8)));
                }
            } else {
                conn = (HttpURLConnection) url.openConnection();
            }
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("User-Agent", "MuseLauncher");
            byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(payload);
            }
            int status = conn.getResponseCode();
            InputStream stream = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String raw = readAll(stream);
            JSONObject data;
            try {
                data = new JSONObject(raw);
            } catch (Exception e) {
                throw new IOException("YesCaptcha 返回非 JSON（HTTP " + status + "）");
            }
            int errorId = data.optInt("errorId", 0);
            if (errorId != 0) {
                String code = data.optString("errorCode", "");
                String desc = data.optString("errorDescription", "");
                throw new IOException("YesCaptcha 错误: " + code + " " + desc);
            }
            if (status >= 400) throw new IOException("YesCaptcha HTTP " + status);
            return data;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String readAll(InputStream stream) throws IOException {
        if (stream == null) return "";
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            StringBuilder out = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) out.append(line);
            return out.toString();
        }
    }

    private static void sleep(long millis) throws IOException {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("YesCaptcha 任务被中断", e);
        }
    }
}
