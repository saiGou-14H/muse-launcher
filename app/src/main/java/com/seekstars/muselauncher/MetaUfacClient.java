package com.seekstars.muselauncher;

import android.content.Context;
import android.util.Log;
import android.webkit.CookieManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Muse/Meta 登录后的 UFAC 纯协议状态机。
 *
 * <p>覆盖：auth/check → OIDC checkpoint → PROCEED → 文字/图片验证码/reCAPTCHA →
 * 自拍上传 → 审核轮询 → 恢复 OIDC → 再次 auth/check。所有请求都走原生 HTTP；
 * Cookie 与账号 WebView 的 CookieManager 实时同步，不依赖页面点击或自动填充。</p>
 */
public final class MetaUfacClient {

    private static final String MUSE = "https://muse.ai";
    private static final String AUTH = "https://auth.meta.com";
    private static final String GRAPHQL = AUTH + "/api/graphql/";

    private static final String DOC_SUBMIT = "29064235276606452";
    private static final String DOC_POLL = "25312397098440351";
    private static final String FRIENDLY_SUBMIT = "FRLUFACSubmitActionMutation";
    private static final String FRIENDLY_POLL = "useFRLUFACRedirectToNextOnceClearedQuery";
    private static final String ASBD_ID = "359341";
    private static final String DEFAULT_DYN =
            "7xe6E5q5U5ObwKBAg5S1Dxu13w8CewSwMwNw9G2S0lW4o0B-q1ew2io2awpUO0n24o5-0Bo7O2l0Fwqo31w"
                    + "9O0H8-U2zxe2GewbS361qw8Xwn82Lw6OyES1Tw8W0Lo6-1FwCwe-1Iw4swUw8S1Tw4-w3C8doW0DE6K";
    private static final String[] STATE_HASHES = {
            "intro_ui_state", "bot_captcha_challenge_ui_state", "image_upload_challenge_ui_state",
            "awaiting_review_ui_state", "completed_ui_state"
    };
    private static final String[] UFAC_TYPENAMES = {
            "UFACIntroState", "UFACBotCaptchaState", "UFACImageUploadChallengeState",
            "UFACAwaitingReviewState"
    };

    private static final Pattern STATE_HASH_RE = Pattern.compile("\"state_hash\"\\s*:\\s*\"([A-Za-z0-9_]+)\"");
    private static final Pattern TYPENAME_RE = Pattern.compile(
            "\"__typename\"\\s*:\\s*\"(" + String.join("|", UFAC_TYPENAMES) + ")\"");
    private static final Pattern ACTOR_RE = Pattern.compile("\"actorID\"\\s*:\\s*\"(\\d+)\"");
    private static final Pattern FRL_ACCOUNT_RE = Pattern.compile("\"frl_account_id\"\\s*:\\s*\"(\\d+)\"");
    private static final Pattern PERSIST_RE = Pattern.compile("\"captcha_persist_data\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern ENROLL_RE = Pattern.compile("\"enrollment_id\"\\s*:\\s*\"(\\d+)\"");
    private static final Pattern CLIENT_ID_RE = Pattern.compile(
            "\"ufac_client\"\\s*:\\s*\\{[^{}]{0,200}?\"id\"\\s*:\\s*\"([^\"]+)\"", Pattern.DOTALL);
    private static final Pattern CAPTCHA_VARIANT_RE = Pattern.compile(
            "\"captcha_variant\"\\s*:\\s*\"([A-Za-z0-9_]+)\"");
    private static final Pattern TEXT_IMG_RE = Pattern.compile(
            "\"text_captcha_image_url\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");

    private static final String[] HU_BROWSER_UA = {
            "Mozilla/5.0 (Linux; Android 15; SM-A5360) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/142.0.0.0 Mobile Safari/537.36"
    };
    private static final String DESKTOP_UA =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/142.0.0.0 Safari/537.36";
    private static final String ACCEPT_LANG = "zh-CN,zh;q=0.9,en;q=0.8";

    private final CookieManager cookies;
    private final String proxyUrl;
    private final String yesCaptchaKey;
    private final String yesCaptchaBase;
    private final byte[] selfie;
    private final int timeoutMs;

    public MetaUfacClient(Context context, CookieManager cookies, String proxyUrl,
                          String yesCaptchaKey, String yesCaptchaBase, byte[] selfie) {
        this.cookies = cookies;
        this.proxyUrl = proxyUrl == null ? "" : proxyUrl.trim();
        this.yesCaptchaKey = yesCaptchaKey == null ? "" : yesCaptchaKey.trim();
        this.yesCaptchaBase = yesCaptchaBase == null || yesCaptchaBase.trim().isEmpty()
                ? "https://api.yescaptcha.com" : yesCaptchaBase.trim();
        this.selfie = selfie == null ? new byte[0] : selfie;
        this.timeoutMs = 45000;
    }

    public static final class Result {
        public boolean ok;
        public String stage = "";
        public String error = "";
        public String stateHash = "";
        public String finalUrl = "";
        public int http;

        static Result ok(String finalUrl) {
            Result r = new Result();
            r.ok = true;
            r.stage = "completed";
            r.finalUrl = finalUrl == null ? "" : finalUrl;
            return r;
        }

        static Result fail(String stage, String error, int http) {
            Result r = new Result();
            r.ok = false;
            r.stage = stage == null ? "" : stage;
            r.error = error == null ? "" : error;
            r.http = http;
            return r;
        }
    }

    public Result ensureSessionAndUfac() {
        try {
            Resp check = authCheck();
            Log.i("MuseUfac", "auth/check HTTP " + check.code);
            if (check.code == 200) {
                JSONObject data = parseJson(check.body);
                if (data.optBoolean("ok", false)) {
                    Log.i("MuseUfac", "auth/check ok, no checkpoint");
                    return Result.ok(check.url);
                }
                String type = data.optString("type", "");
                if ("checkpointRequired".equals(type) || !data.optString("checkpoint_url", "").isEmpty()) {
                    return solveCheckpointFlow(data.optString("checkpoint_url",
                            data.optString("checkpointUrl", "")), check.url);
                }
            }
            if (check.code == 401) {
                return Result.fail("auth_check", "会话失效（401）", check.code);
            }
            if (check.code == 403) {
                JSONObject data = parseJson(check.body);
                String type = data.optString("type", "");
                String reason = data.optString("reason", "");
                if ("checkpointRequired".equals(type) || data.has("checkpoint_url")
                        || data.has("checkpointUrl")) {
                    String cp = data.optString("checkpoint_url", data.optString("checkpointUrl", ""));
                    return solveCheckpointFlow(cp, check.url);
                }
                if ("hatchAdmissionInvalidated".equals(type)) {
                    return Result.fail("access_verification",
                            "账号通过人机验证后仍需年龄验证/绑信用卡: " + reason, check.code);
                }
            }
            return Result.fail("auth_check", "auth/check HTTP " + check.code, check.code);
        } catch (Exception e) {
            return Result.fail("auth_check", "auth/check 异常: " + e.getMessage(), 0);
        }
    }

    private Result solveCheckpointFlow(String checkpointUrl, String referer) {
        try {
            Page page;
            if (checkpointUrl != null && checkpointUrl.startsWith("https://auth.meta.com/")) {
                Resp direct = request("GET", checkpointUrl, navHeaders(MUSE + "/", true),
                        null, true, timeoutMs);
                page = new Page();
                page.html = direct.body;
                page.url = direct.url;
                if (direct.code != 200) page.error = "checkpoint 页 HTTP " + direct.code;
                Log.i("MuseUfac", "direct checkpoint url=" + direct.url.split("\\?")[0]);
            } else {
                page = openCheckpointPage();
            }
            if (page == null || page.html == null || page.html.isEmpty()) {
                Log.w("MuseUfac", "open checkpoint failed: " + (page == null ? "null" : page.error));
                return Result.fail("checkpoint",
                        page == null ? "打开 checkpoint 页失败" : page.error, 0);
            }
            Log.i("MuseUfac", "checkpoint page url=" + page.url);
            Checkpoint quick = parseCheckpointPage(page.html);
            if (!quick.ok) {
                String h = page.html;
                if (h.contains("frl_credit_card") || h.contains("カードで本人確認")
                        || h.contains("カードを追加") || h.contains("credit card")) {
                    return Result.fail("frl_credit_card", "账号进入绑信用卡/年龄验证", 0);
                }
            }
            Result solved = solveCheckpoint(page.html, page.url);
            if (!solved.ok) return solved;
            Resp check = authCheck();
            if (check.code == 200) {
                JSONObject data = parseJson(check.body);
                if (data.optBoolean("ok", false)) return Result.ok(check.url);
            }
            if (check.code == 403) {
                JSONObject data = parseJson(check.body);
                if ("hatchAdmissionInvalidated".equals(data.optString("type", ""))) {
                    return Result.fail("access_verification",
                            "人机验证已通过，但账号仍需年龄验证/绑信用卡: "
                                    + data.optString("reason", ""), check.code);
                }
                if ("checkpointRequired".equals(data.optString("type", ""))) {
                    return Result.fail("checkpoint", "人机验证已通过但 checkpoint 仍未清除", check.code);
                }
            }
            return Result.fail("auth_check", "checkpoint 后 auth/check HTTP " + check.code, check.code);
        } catch (Exception e) {
            return Result.fail("checkpoint", "checkpoint 异常: " + e.getMessage(), 0);
        }
    }

    private Resp authCheck() throws IOException {
        Map<String, String> h = new HashMap<>();
        h.put("Accept", "*/*");
        h.put("Origin", MUSE);
        h.put("Referer", MUSE + "/");
        h.put("Cache-Control", "no-cache");
        h.put("Pragma", "no-cache");
        h.put("User-Agent", DESKTOP_UA);
        h.put("sec-fetch-site", "same-origin");
        h.put("sec-fetch-mode", "cors");
        h.put("sec-fetch-dest", "empty");
        h.put("accept-language", ACCEPT_LANG);
        return request("POST", MUSE + "/api/auth/check", h, new byte[0], false, timeoutMs);
    }

    private Page openCheckpointPage() throws IOException {
        Page out = new Page();
        Map<String, String> h = navHeaders(MUSE + "/", false);
        Resp r1 = request("GET", MUSE + "/api/oidc/start?checkpoint=1&return_to=%2F",
                h, null, false, timeoutMs);
        String loc1 = r1.location;
        if (loc1 == null || loc1.isEmpty()) {
            if (r1.code == 200 && r1.body.contains("state_hash")) {
                out.html = r1.body;
                out.url = r1.url;
                return out;
            }
            out.error = "oidc/start HTTP " + r1.code;
            return out;
        }
        String url1 = resolve(r1.url, loc1);
        Resp r2 = request("GET", url1, navHeaders(MUSE + "/", true), null, false, timeoutMs);
        if (r2.code == 200 && r2.body.contains("state_hash")) {
            out.html = r2.body;
            out.url = r2.url;
            return out;
        }
        String loc2 = r2.location == null ? "" : r2.location;
        if (loc2.contains("checkpoints")) {
            String cpUrl = resolve(r2.url, loc2);
            Resp page = request("GET", cpUrl, navHeaders(MUSE + "/", true), null, true, timeoutMs);
            if (page.code != 200) {
                out.error = "checkpoint 页 HTTP " + page.code;
                return out;
            }
            out.html = page.body;
            out.url = page.url;
            return out;
        }
        if (loc2.contains("force_reauth")) {
            out.error = "reauth";
            return out;
        }
        out.error = r2.code == 200 ? "oidc 页面没有 UFAC 状态" : "auth/oidc HTTP " + r2.code;
        return out;
    }

    private Result solveCheckpoint(String pageHtml, String checkpointUrl) {
        Checkpoint cp = parseCheckpointPage(pageHtml);
        if (!cp.ok) return Result.fail("parse", "读不到 UFAC 状态", 0);
        Ctx ctx = buildContext(pageHtml);
        if (cp.actorId.isEmpty()) return Result.fail("parse", "checkpoint 页缺少 actorID", 0);

        String stateHash = cp.stateHash;
        String typename = cp.typename;
        String persist = cp.persist;
        String enrollment = cp.enrollment;
        String variant = cp.variant.toUpperCase(Locale.ROOT);
        String textImg = cp.textImg;
        String resume = extractNextUrl(checkpointUrl);
        if (resume.isEmpty()) resume = cp.nextUrl;
        int mutationId = 1;

        for (int step = 0; step < 14; step++) {
            Log.i("MuseUfac", "step=" + step + " state=" + stateHash
                    + " variant=" + variant + " enrollment=" + (!enrollment.isEmpty()));
            if ("completed_ui_state".equals(stateHash)) break;
            if ("frl_credit_card".equals(stateHash)) {
                return Result.fail(stateHash, "账号进入绑信用卡/年龄验证", 0);
            }
            String before = stateHash;
            if ("intro_ui_state".equals(stateHash) || "UFACIntroState".equals(typename)) {
                Submit res = submitAction(ctx, cp.actorId, "PROCEED", mutationId++,
                        "", "", null, null, checkpointUrl);
                if (!res.ok) return Result.fail(stateHash, res.error, res.http);
                State s = applyState(res, stateHash, typename, persist, enrollment, variant, textImg);
                stateHash = s.stateHash; typename = s.typename; persist = s.persist;
                enrollment = s.enrollment; variant = s.variant; textImg = s.textImg;
                if (stateHash.equals(before)) {
                    return Result.fail(stateHash, "PROCEED 后状态未推进", res.http);
                }
                continue;
            }
            if ("bot_captcha_challenge_ui_state".equals(stateHash)
                    || "UFACBotCaptchaState".equals(typename)) {
                boolean passed = false;
                String lastErr = "";
                if ("TEXT_CAPTCHA".equals(variant) || (variant.isEmpty() && !textImg.isEmpty())) {
                    for (int attempt = 0; attempt < 3; attempt++) {
                        if (textImg.isEmpty()) {
                            lastErr = "缺少文字验证码图片 URL";
                            break;
                        }
                        String prev = textImg;
                        try {
                            byte[] img = fetchImage(textImg);
                            String answer = new YesCaptchaClient(yesCaptchaKey, yesCaptchaBase, proxyUrl)
                                    .solveImage(img, "https://auth.meta.com/");
                            answer = alnum(answer);
                            if (answer.isEmpty()) throw new IOException("识别结果为空");
                            Submit res = submitAction(ctx, cp.actorId, "SUBMIT_BOT_CAPTCHA_RESPONSE",
                                    mutationId++, persist, answer, null, null, checkpointUrl);
                            if (!res.ok) return Result.fail(stateHash, res.error, res.http);
                            State s = applyState(res, stateHash, typename, persist, enrollment,
                                    variant, textImg);
                            stateHash = s.stateHash; typename = s.typename; persist = s.persist;
                            enrollment = s.enrollment; variant = s.variant; textImg = s.textImg;
                            if (!stateHash.equals(before)
                                    || (!variant.isEmpty() && !"TEXT_CAPTCHA".equals(variant))) {
                                passed = true;
                                break;
                            }
                            if (textImg.isEmpty() || textImg.equals(prev)) {
                                Submit refresh = submitAction(ctx, cp.actorId, "REFRESH_UI",
                                        mutationId++, "", "", null, null, checkpointUrl);
                                if (refresh.ok) {
                                    State sr = applyState(refresh, stateHash, typename, persist,
                                            enrollment, variant, textImg);
                                    stateHash = sr.stateHash; typename = sr.typename;
                                    persist = sr.persist; enrollment = sr.enrollment;
                                    variant = sr.variant; textImg = sr.textImg;
                                }
                            }
                        } catch (Exception e) {
                            lastErr = "图片验证码识别失败: " + e.getMessage();
                            break;
                        }
                    }
                } else {
                    try {
                        String token = new YesCaptchaClient(yesCaptchaKey, yesCaptchaBase, proxyUrl)
                                .solveRecaptcha(YesCaptchaClient.DEFAULT_SITE_REFERER,
                                        YesCaptchaClient.DEFAULT_SITE_KEY);
                        Submit res = submitAction(ctx, cp.actorId, "SUBMIT_BOT_CAPTCHA_RESPONSE",
                                mutationId++, persist, token, null, null, checkpointUrl);
                        if (!res.ok) return Result.fail(stateHash, res.error, res.http);
                        State s = applyState(res, stateHash, typename, persist, enrollment,
                                variant, textImg);
                        stateHash = s.stateHash; typename = s.typename; persist = s.persist;
                        enrollment = s.enrollment; variant = s.variant; textImg = s.textImg;
                        passed = !stateHash.equals(before);
                    } catch (Exception e) {
                        lastErr = "reCAPTCHA 识别失败: " + e.getMessage();
                    }
                }
                if (!passed) {
                    return Result.fail(stateHash, lastErr.isEmpty() ? "人机验证未通过" : lastErr, 0);
                }
                continue;
            }
            if ("image_upload_challenge_ui_state".equals(stateHash)
                    || "UFACImageUploadChallengeState".equals(typename)) {
                if (selfie.length == 0) {
                    return Result.fail(stateHash, "该 checkpoint 要求自拍上传，请先在全局设置选择自拍", 0);
                }
                String enrollCtx = cp.clientId.isEmpty() || "__UFAC_CLIENT__".equals(cp.clientId)
                        ? null : cp.clientId;
                Submit res = submitAction(ctx, cp.actorId, "UPLOAD_IMAGE", mutationId++,
                        "", "", "uploadedFile", new Upload("selfie.jpg", selfie, "image/jpeg"),
                        checkpointUrl, enrollCtx);
                if (!res.ok) return Result.fail(stateHash, res.error, res.http);
                State s = applyState(res, stateHash, typename, persist, enrollment, variant, textImg);
                stateHash = s.stateHash; typename = s.typename; persist = s.persist;
                enrollment = s.enrollment; variant = s.variant; textImg = s.textImg;
                if (stateHash.equals(before)) {
                    return Result.fail(stateHash, "自拍上传后状态未推进", res.http);
                }
                continue;
            }
            if ("awaiting_review_ui_state".equals(stateHash)
                    || "UFACAwaitingReviewState".equals(typename)) {
                if (enrollment.isEmpty()) {
                    return Result.fail(stateHash, "缺少 enrollment_id", 0);
                }
                Poll p = pollUntilCleared(ctx, cp.actorId, enrollment, checkpointUrl);
                if (p.ok) {
                    stateHash = "completed_ui_state";
                    break;
                }
                if (!p.otherState.isEmpty()) {
                    stateHash = p.otherState;
                    continue;
                }
                return Result.fail(stateHash, p.error.isEmpty() ? "审核轮询未完成" : p.error, p.http);
            }
            return Result.fail(stateHash.isEmpty() ? typename : stateHash,
                    "未知 checkpoint 阶段: " + (stateHash.isEmpty() ? typename : stateHash), 0);
        }
        if (!"completed_ui_state".equals(stateHash)) {
            return Result.fail(stateHash, "checkpoint 状态机未完成", 0);
        }
        Log.i("MuseUfac", "checkpoint completed, follow resume");
        if (resume.isEmpty()) {
            return Result.fail(stateHash, "缺少 next 恢复链接", 0);
        }
        try {
            Resp rr = followGet(resume, 15);
            if (rr.code < 200 || rr.code >= 400) {
                return Result.fail(stateHash, "跟随恢复链失败: HTTP " + rr.code, rr.code);
            }
            return Result.ok(rr.url);
        } catch (Exception e) {
            return Result.fail(stateHash, "跟随恢复链失败: " + e.getMessage(), 0);
        }
    }

    private static final class State {
        String stateHash, typename, persist, enrollment, variant, textImg;
    }

    private State applyState(Submit res, String oldHash, String oldType, String oldPersist,
                             String oldEnrollment, String oldVariant, String oldImg) {
        State s = new State();
        s.stateHash = res.stateHash.isEmpty() ? oldHash : res.stateHash;
        s.typename = res.typename.isEmpty() ? oldType : res.typename;
        s.persist = oldPersist;
        s.enrollment = oldEnrollment;
        s.variant = oldVariant;
        s.textImg = oldImg;
        JSONObject st = res.state == null ? new JSONObject() : res.state;
        String v = st.optString("captcha_variant", "");
        if (!v.isEmpty()) s.variant = v.toUpperCase(Locale.ROOT);
        String img = st.optString("text_captcha_image_url", "");
        if (!img.isEmpty()) s.textImg = img;
        String p = st.optString("captcha_persist_data", "");
        if (!p.isEmpty()) s.persist = p;
        else if (!"bot_captcha_challenge_ui_state".equals(s.stateHash)) s.persist = "";
        String e = st.optString("enrollment_id", "");
        if (e.isEmpty()) {
            JSONObject renderer = st.optJSONObject("awaiting_review_state_renderer");
            if (renderer != null) e = renderer.optString("enrollment_id", "");
        }
        if (!e.isEmpty()) s.enrollment = e;
        return s;
    }

    private Submit submitAction(Ctx ctx, String actorId, String action, int mutationId,
                                String persist, String captchaToken, String uploadName,
                                Upload upload, String referer) {
        return submitAction(ctx, actorId, action, mutationId, persist, captchaToken,
                uploadName, upload, referer, null);
    }

    private Submit submitAction(Ctx ctx, String actorId, String action, int mutationId,
                                String persist, String captchaToken, String uploadName,
                                Upload upload, String referer, String enrollmentId) {
        Submit out = new Submit();
        try {
            JSONObject input = new JSONObject();
            input.put("actor_id", actorId);
            input.put("client_mutation_id", String.valueOf(mutationId));
            input.put("action", action);
            if (persist != null && !persist.isEmpty()) input.put("bot_captcha_persist_data", persist);
            if (captchaToken != null && !captchaToken.isEmpty()) input.put("bot_captcha_response", captchaToken);
            if (uploadName != null && !uploadName.isEmpty()) input.put("uploaded_image_file", uploadName);
            input.put("caller", JSONObject.NULL);
            if (enrollmentId == null || enrollmentId.isEmpty()) input.put("enrollment_id", JSONObject.NULL);
            else input.put("enrollment_id", enrollmentId);
            JSONObject vars = new JSONObject();
            vars.put("input", input);
            vars.put("scale", 1);

            LinkedHashMap<String, String> fields = graphqlFields(ctx, actorId, vars.toString(),
                    DOC_SUBMIT, FRIENDLY_SUBMIT);
            Map<String, Upload> uploads = new LinkedHashMap<>();
            if (upload != null && uploadName != null && !uploadName.isEmpty()) uploads.put(uploadName, upload);
            Resp r = postGraphql(ctx, fields, referer, uploads, false);
            out.http = r.code;
            JSONObject data = parseJson(r.body);
            JSONArray errs = data.optJSONArray("errors");
            if (errs != null && errs.length() > 0) {
                JSONObject first = errs.optJSONObject(0);
                out.error = first == null ? errs.optString(0) : first.optString("message",
                        first.optString("summary", first.toString()));
                return out;
            }
            JSONObject d = data.optJSONObject("data");
            JSONObject act = d == null ? null : d.optJSONObject("ufac_client_submit_action");
            JSONObject uc = act == null ? null : act.optJSONObject("ufac_client");
            if (uc == null) {
                if (out.error.isEmpty()) out.error = "HTTP " + r.code + " 响应没有 ufac_client";
                return out;
            }
            out.ok = true;
            out.stateHash = uc.optString("state_hash", "");
            out.state = uc.optJSONObject("state");
            out.typename = out.state == null ? "" : out.state.optString("__typename", "");
            return out;
        } catch (Exception e) {
            out.error = e.getClass().getSimpleName() + ": " + e.getMessage();
            return out;
        }
    }

    private Resp postGraphql(Ctx ctx, LinkedHashMap<String, String> fields, String referer,
                             Map<String, Upload> uploads, boolean urlencoded) throws IOException {
        Map<String, String> h = new HashMap<>();
        h.put("Accept", "*/*");
        h.put("Origin", AUTH);
        h.put("Referer", referer == null || referer.isEmpty() ? AUTH + "/" : referer);
        h.put("x-fb-lsd", ctx.lsd);
        h.put("x-asbd-id", ASBD_ID);
        h.put("x-fb-entry-nonce", b36(8));
        h.put("priority", "u=1, i");
        h.put("accept-language", ACCEPT_LANG);
        h.put("sec-fetch-site", "same-origin");
        h.put("sec-fetch-mode", "cors");
        h.put("sec-fetch-dest", "empty");
        h.put("User-Agent", DESKTOP_UA);
        byte[] body;
        String contentType;
        String url;
        if (urlencoded) {
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> e : fields.entrySet()) {
                if (sb.length() > 0) sb.append('&');
                sb.append(URLEncoder.encode(e.getKey(), "UTF-8")).append('=')
                        .append(URLEncoder.encode(e.getValue() == null ? "" : e.getValue(), "UTF-8"));
            }
            body = sb.toString().getBytes(StandardCharsets.UTF_8);
            contentType = "application/x-www-form-urlencoded";
            url = GRAPHQL;
        } else {
            Multipart mp = multipart(fields, uploads);
            body = mp.body;
            contentType = mp.contentType;
            url = GRAPHQL + "?fb_dtsg=" + URLEncoder.encode(fields.get("fb_dtsg"), "UTF-8")
                    + "&jazoest=" + URLEncoder.encode(fields.get("jazoest"), "UTF-8")
                    + "&lsd=" + URLEncoder.encode(ctx.lsd, "UTF-8");
        }
        h.put("Content-Type", contentType);
        return request("POST", url, h, body, false, timeoutMs);
    }

    private LinkedHashMap<String, String> graphqlFields(Ctx ctx, String actorId, String variables,
                                                         String docId, String friendly) {
        LinkedHashMap<String, String> f = new LinkedHashMap<>();
        f.put("av", actorId);
        f.putAll(cometFields(ctx));
        f.put("fb_dtsg", ctx.dtsg);
        f.put("jazoest", jazoest(ctx.dtsg));
        f.put("lsd", ctx.lsd);
        f.put("__jssesw", "1");
        f.put("fb_api_caller_class", "RelayModern");
        f.put("fb_api_req_friendly_name", friendly);
        f.put("server_timestamps", "true");
        f.put("variables", variables);
        f.put("doc_id", docId);
        return f;
    }

    private LinkedHashMap<String, String> cometFields(Ctx ctx) {
        LinkedHashMap<String, String> f = new LinkedHashMap<>();
        f.put("__user", "0");
        f.put("__a", "1");
        f.put("__req", nextReq(ctx));
        f.put("__hs", ctx.hs);
        f.put("dpr", "1");
        f.put("__ccg", "EXCELLENT");
        f.put("__rev", ctx.rev);
        f.put("__s", ctx.s);
        f.put("__hsi", ctx.hsi);
        f.put("__dyn", ctx.dyn);
        f.put("__csr", ctx.csr);
        f.put("__hsdp", "");
        f.put("__hblp", "");
        f.put("__sjsp", "");
        f.put("__comet_req", ctx.comet);
        f.put("__spin_r", ctx.spinR);
        f.put("__spin_b", ctx.spinB);
        f.put("__spin_t", ctx.spinT);
        f.put("__jssesw", "1");
        return f;
    }

    private Poll pollUntilCleared(Ctx ctx, String actorId, String enrollmentId, String referer) {
        Poll last = new Poll();
        long deadline = System.currentTimeMillis() + 180000L;
        int nullStreak = 0;
        while (System.currentTimeMillis() < deadline) {
            try {
                JSONObject vars = new JSONObject();
                vars.put("enrollmentId", enrollmentId);
                vars.put("polling", true);
                LinkedHashMap<String, String> f = graphqlFields(ctx, actorId, vars.toString(),
                        DOC_POLL, FRIENDLY_POLL);
                Resp r = postGraphql(ctx, f, referer, null, true);
                last.http = r.code;
                JSONObject data = parseJson(r.body);
                JSONArray errs = data.optJSONArray("errors");
                if (errs != null && errs.length() > 0) {
                    JSONObject first = errs.optJSONObject(0);
                    last.error = first == null ? errs.optString(0) : first.optString("message",
                            first.optString("summary", first.toString()));
                    return last;
                }
                JSONObject d = data.optJSONObject("data");
                JSONObject uc = d == null ? null : d.optJSONObject("ufac_client");
                if (uc == null) {
                    nullStreak++;
                    if (nullStreak >= 8) {
                        last.error = "ufac_client_null_repeated";
                        return last;
                    }
                } else {
                    nullStreak = 0;
                    String sh = uc.optString("state_hash", "");
                    last.stateHash = sh;
                    if ("completed_ui_state".equals(sh)) {
                        last.ok = true;
                        return last;
                    }
                    if (!"awaiting_review_ui_state".equals(sh) && !sh.isEmpty()) {
                        last.otherState = sh;
                        return last;
                    }
                }
            } catch (Exception e) {
                last.error = e.getClass().getSimpleName() + ": " + e.getMessage();
                return last;
            }
            try {
                Thread.sleep(1000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                last.error = "poll interrupted";
                return last;
            }
        }
        last.error = "poll timeout 180s";
        return last;
    }

    private byte[] fetchImage(String url) throws IOException {
        Map<String, String> h = new HashMap<>();
        h.put("Accept", "image/*");
        h.put("Referer", "https://auth.meta.com/");
        h.put("User-Agent", DESKTOP_UA);
        Resp r = request("GET", url, h, null, true, timeoutMs);
        if (r.code != 200 || r.bytes == null || r.bytes.length == 0) {
            throw new IOException("下载验证码图片 HTTP " + r.code);
        }
        return r.bytes;
    }

    private Resp followGet(String url, int maxHops) throws IOException {
        Resp r = request("GET", url, navHeaders("", false), null, false, timeoutMs);
        int hop = 0;
        while (r.code >= 300 && r.code < 400 && r.location != null && !r.location.isEmpty()
                && hop < maxHops) {
            url = resolve(r.url, r.location);
            r = request("GET", url, navHeaders("", false), null, false, timeoutMs);
            hop++;
        }
        return r;
    }

    private Map<String, String> navHeaders(String referer, boolean crossSite) {
        Map<String, String> h = new HashMap<>();
        h.put("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8");
        h.put("User-Agent", DESKTOP_UA);
        h.put("accept-language", ACCEPT_LANG);
        h.put("sec-fetch-mode", "navigate");
        h.put("sec-fetch-dest", "document");
        h.put("upgrade-insecure-requests", "1");
        if (referer != null && !referer.isEmpty()) {
            h.put("Referer", referer);
            h.put("sec-fetch-site", crossSite ? "cross-site" : "same-origin");
        } else {
            h.put("sec-fetch-site", "none");
        }
        return h;
    }

    private Resp request(String method, String url, Map<String, String> headers, byte[] body,
                         boolean follow, int timeout) throws IOException {
        int hops = 0;
        Resp last = null;
        while (hops < 8) {
            last = requestOnce(method, url, headers, body, timeout);
            if (!follow || last.code < 300 || last.code >= 400 || last.location.isEmpty()) return last;
            url = resolve(last.url, last.location);
            method = "GET";
            body = null;
            hops++;
        }
        return last;
    }

    private Resp requestOnce(String method, String url, Map<String, String> headers, byte[] body,
                             int timeout) throws IOException {
        HttpURLConnection conn = null;
        Resp out = new Resp();
        try {
            URL u = new URL(url);
            MediaDownloadHelper.ProxySpec ps = MediaDownloadHelper.parseProxy(proxyUrl);
            if (ps != null) {
                Proxy proxy = new Proxy(ps.type, InetSocketAddress.createUnresolved(ps.host, ps.port));
                conn = (HttpURLConnection) u.openConnection(proxy);
                if (ps.type == Proxy.Type.HTTP && ps.user != null) {
                    String cred = ps.user + ":" + ps.pass;
                    conn.setRequestProperty("Proxy-Authorization", "Basic "
                            + Base64.getEncoder().encodeToString(cred.getBytes(StandardCharsets.UTF_8)));
                }
            } else {
                conn = (HttpURLConnection) u.openConnection();
            }
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(Math.min(timeout, 20000));
            conn.setReadTimeout(timeout);
            conn.setRequestMethod(method);
            Map<String, String> h = new HashMap<>(headers);
            String cookie = cookies == null ? null : cookies.getCookie(url);
            if (cookie != null && !cookie.isEmpty()) h.putIfAbsent("Cookie", cookie);
            for (Map.Entry<String, String> e : h.entrySet()) {
                if (e.getValue() != null) conn.setRequestProperty(e.getKey(), e.getValue());
            }
            if (body != null) {
                conn.setDoOutput(true);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(body);
                }
            }
            out.code = conn.getResponseCode();
            out.url = url;
            out.location = conn.getHeaderField("Location");
            if (out.location == null) out.location = "";
            Map<String, List<String>> hf = conn.getHeaderFields();
            for (Map.Entry<String, List<String>> e : hf.entrySet()) {
                if (e.getKey() != null && "Set-Cookie".equalsIgnoreCase(e.getKey())) {
                    for (String c : e.getValue()) {
                        if (cookies != null) cookies.setCookie(url, c);
                    }
                }
            }
            if (cookies != null) cookies.flush();
            InputStream in = out.code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            out.bytes = readAll(in);
            out.body = new String(out.bytes, StandardCharsets.UTF_8);
            return out;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        if (in == null) return new byte[0];
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    private static String resolve(String base, String loc) {
        try {
            return new URL(new URL(base), loc).toString();
        } catch (Exception e) {
            return loc;
        }
    }

    private static JSONObject parseJson(String text) {
        if (text == null) return new JSONObject();
        String s = text;
        int cut = s.indexOf("for (;;);");
        if (cut >= 0) s = s.substring(cut + 8);
        try {
            return new JSONObject(s.trim());
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private static String alnum(String s) {
        if (s == null) return "";
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isLetterOrDigit(c)) out.append(c);
        }
        return out.toString();
    }

    private static String jazoest(String token) {
        String t = token == null ? "x" : token;
        int sum = 0;
        for (int i = 0; i < t.length(); i++) sum += t.charAt(i);
        return "2" + (sum % 10000);
    }

    private static String b36(int n) {
        String chars = "0123456789abcdefghijklmnopqrstuvwxyz";
        Random r = new Random();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append(chars.charAt(r.nextInt(chars.length())));
        return sb.toString();
    }

    private static String nextReq(Ctx ctx) {
        int seq = Math.abs(ctx.reqSeq++) % 35;
        return String.valueOf("123456789abcdefghijklmnopqrstuvwxyz".charAt(seq));
    }

    private static Checkpoint parseCheckpointPage(String html) {
        Checkpoint cp = new Checkpoint();
        cp.stateHash = grab(html, STATE_HASH_RE);
        cp.typename = grab(html, TYPENAME_RE);
        cp.actorId = grab(html, ACTOR_RE);
        cp.persist = grab(html, PERSIST_RE);
        cp.enrollment = grab(html, ENROLL_RE);
        cp.clientId = grab(html, CLIENT_ID_RE);
        cp.variant = grab(html, CAPTCHA_VARIANT_RE);
        String rawImg = grab(html, TEXT_IMG_RE);
        if (!rawImg.isEmpty()) {
            try {
                Object v = new org.json.JSONTokener("\"" + rawImg + "\"").nextValue();
                cp.textImg = String.valueOf(v);
            } catch (Exception e) {
                cp.textImg = rawImg;
            }
        }
        try {
            Matcher nm = Pattern.compile("\"next\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
                    .matcher(html == null ? "" : html);
            while (nm.find()) {
                Object v = new org.json.JSONTokener("\"" + nm.group(1) + "\"").nextValue();
                String s = String.valueOf(v);
                if (s.contains("auth.meta.com") && s.contains("recover")) {
                    cp.nextUrl = s;
                    break;
                }
            }
        } catch (Exception ignored) {
        }
        cp.ok = (!cp.stateHash.isEmpty() || !cp.typename.isEmpty()) && html.contains("ufac_client");
        return cp;
    }

    private static String grab(String text, Pattern p) {
        if (text == null) return "";
        Matcher m = p.matcher(text);
        return m.find() ? m.group(1) : "";
    }

    private static Ctx buildContext(String html) {
        Ctx c = new Ctx();
        String text = html == null ? "" : html;
        c.lsd = grab(text, Pattern.compile("\\[\"LSD\",\\[\\],\\{\"token\":\"([^\"]+)\""));
        if (c.lsd.isEmpty()) {
            c.lsd = grab(text, Pattern.compile("\"LSD\".{0,160}?\"token\"\\s*:\\s*\"([^\"]+)\""));
        }
        c.dtsg = grab(text, Pattern.compile("\\[\"DTSGInitialData\",\\[\\],\\{\"token\":\"([^\"]+)\""));
        if (c.dtsg.isEmpty()) {
            c.dtsg = grab(text, Pattern.compile("\"DTSGInitialData\"[^{}]{0,40}?\\{[^{}]{0,200}?\"token\"\\s*:\\s*\"([^\"]+)\""));
        }
        c.rev = grab(text, Pattern.compile("\"server_revision\":(\\d+)"));
        if (c.rev.isEmpty()) c.rev = "1058561571";
        c.hs = grab(text, Pattern.compile("\"haste_session\":\"([^\"]+)\""));
        c.hsi = grab(text, Pattern.compile("\"hsi\":\"(\\d+)\""));
        c.spinR = grab(text, Pattern.compile("\"__spin_r\":(\\d+)"));
        if (c.spinR.isEmpty()) c.spinR = c.rev;
        c.spinB = grab(text, Pattern.compile("\"__spin_b\":\"([^\"]+)\""));
        if (c.spinB.isEmpty()) c.spinB = "trunk";
        c.spinT = grab(text, Pattern.compile("\"__spin_t\":(\\d+)"));
        if (c.spinT.isEmpty()) c.spinT = String.valueOf(System.currentTimeMillis() / 1000L);
        c.comet = grab(text, Pattern.compile("\"comet_env\":(\\d+)"));
        if (c.comet.isEmpty()) c.comet = "33";
        c.s = b36(6) + ":" + b36(6) + ":" + b36(6);
        c.dyn = grab(text, Pattern.compile("\"__dyn\"\\s*:\\s*\"([^\"]*)\""));
        if (c.dyn.isEmpty()) c.dyn = DEFAULT_DYN;
        c.csr = grab(text, Pattern.compile("\"__csr\"\\s*:\\s*\"([^\"]*)\""));
        return c;
    }

    private static String extractNextUrl(String checkpointUrl) {
        try {
            String q = new URL(checkpointUrl).getQuery();
            if (q == null) return "";
            for (String part : q.split("&")) {
                int eq = part.indexOf('=');
                if (eq > 0 && "next".equals(part.substring(0, eq))) {
                    return java.net.URLDecoder.decode(part.substring(eq + 1), "UTF-8");
                }
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    private static final class Resp {
        int code;
        String body = "";
        String location = "";
        String url = "";
        byte[] bytes = new byte[0];
    }

    private static final class Page {
        String html = "";
        String url = "";
        String error = "";
    }

    private static final class Checkpoint {
        boolean ok;
        String stateHash = "", typename = "", actorId = "", persist = "", variant = "",
                textImg = "", enrollment = "", clientId = "", nextUrl = "";
    }

    private static final class Ctx {
        String lsd = "", dtsg = "", rev = "", hs = "", hsi = "", spinR = "", spinB = "",
                spinT = "", comet = "33", s = "", dyn = "", csr = "";
        int reqSeq = 0;
    }

    private static final class Submit {
        boolean ok;
        int http;
        String stateHash = "", typename = "", error = "";
        JSONObject state;
    }

    private static final class Poll {
        boolean ok;
        int http;
        String stateHash = "", error = "", otherState = "";
    }

    private static final class Upload {
        final String filename;
        final byte[] data;
        final String ctype;

        Upload(String filename, byte[] data, String ctype) {
            this.filename = filename;
            this.data = data;
            this.ctype = ctype;
        }
    }

    private static final class Multipart {
        byte[] body;
        String contentType;
    }

    private static Multipart multipart(Map<String, String> fields, Map<String, Upload> uploads) {
        String boundary = "----WebKitFormBoundary" + b36(16);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            for (Map.Entry<String, String> e : fields.entrySet()) {
                out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\""
                        + e.getKey() + "\"\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                out.write((e.getValue() == null ? "" : e.getValue()).getBytes(StandardCharsets.UTF_8));
                out.write("\r\n".getBytes(StandardCharsets.UTF_8));
            }
            if (uploads != null) {
                for (Map.Entry<String, Upload> e : uploads.entrySet()) {
                    Upload u = e.getValue();
                    out.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\""
                            + e.getKey() + "\"; filename=\"" + u.filename + "\"\r\nContent-Type: "
                            + u.ctype + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                    out.write(u.data);
                    out.write("\r\n".getBytes(StandardCharsets.UTF_8));
                }
            }
            out.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
            Multipart mp = new Multipart();
            mp.body = out.toByteArray();
            mp.contentType = "multipart/form-data; boundary=" + boundary;
            return mp;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
