package com.seekstars.muselauncher;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.IOException;

/** 登录/验证助手：认证页判定、YesCaptcha 设置加密、自动填充与验证码脚本。 */
public class VerificationSettingsTest {

    @Test
    public void authPageOnlyMetaOrMuseLoginPaths() {
        assertTrue(MuseUrlHelper.isAuthPage("https://auth.meta.com/login/"));
        assertTrue(MuseUrlHelper.isAuthPage("https://accountscenter.meta.com/"));
        assertTrue(MuseUrlHelper.isAuthPage("https://muse.ai/login"));
        assertTrue(MuseUrlHelper.isAuthPage("https://www.muse.ai/signup?x=1"));
        assertFalse(MuseUrlHelper.isAuthPage("https://muse.ai/"));
        assertFalse(MuseUrlHelper.isAuthPage("https://muse.ai/thread/1"));
        assertFalse(MuseUrlHelper.isAuthPage("https://evil-muse.ai/login"));
        assertFalse(MuseUrlHelper.isAuthPage("about:blank"));
    }

    @Test
    public void yesCaptchaSettingsAreEncryptedAndRoundTrip() throws Exception {
        AccountsStoreTest.FakeKv kv = new AccountsStoreTest.FakeKv();
        ProxyCrypto crypto = new ProxyCrypto(new ProxyCrypto.MemoryKeyProvider());
        AccountsStore store = new AccountsStore(kv, crypto);
        store.setYesCaptchaKey("test-client-key");
        store.setYesCaptchaBase("https://captcha.example.test");
        store.setYesCaptchaEnabled(false);
        store.setAutoLoginEnabled(false);
        store.setAutoSelfieEnabled(false);

        String persisted = kv.getString("yescaptcha_key", "");
        assertFalse(persisted.contains("test-client-key"));
        assertTrue(persisted.contains("ENC1:"));
        assertEquals("test-client-key", store.getYesCaptchaKey());
        assertEquals("https://captcha.example.test", store.getYesCaptchaBase());
        assertFalse(store.isYesCaptchaEnabled());
        assertFalse(store.isAutoLoginEnabled());
        assertFalse(store.isAutoSelfieEnabled());

        AccountsStore reloaded = new AccountsStore(kv, crypto);
        assertEquals("test-client-key", reloaded.getYesCaptchaKey());
        assertEquals("https://captcha.example.test", reloaded.getYesCaptchaBase());
        assertFalse(reloaded.isYesCaptchaEnabled());
    }

    @Test
    public void loginScriptContainsOnlyProvidedAccountData() {
        Account a = new Account(1, "test");
        a.email = "user@example.test";
        a.password = "NotARealPassword!";
        a.totpSecret = "JBSWY3DPEHPK3PXP";
        String script = LoginAutomation.buildFillScript(a);
        assertTrue(script.contains("user@example.test"));
        assertTrue(script.contains("NotARealPassword!"));
        assertTrue(script.contains("one-time-code"));
        assertTrue(script.contains("clickNext"));
        assertEquals("", LoginAutomation.buildFillScript(new Account(2, "empty")));
    }

    @Test
    public void captchaScriptsCoverImageAndRecaptcha() {
        assertTrue(CaptchaAutomation.buildFindImageScript().contains("tfbimage"));
        assertTrue(CaptchaAutomation.buildFillImageAnswerScript("123456").contains("123456"));
        assertTrue(CaptchaAutomation.buildFindRecaptchaScript().contains("data-sitekey"));
        assertTrue(CaptchaAutomation.buildFillRecaptchaTokenScript("token").contains("g-recaptcha-response"));
    }

    @Test
    public void yesCaptchaWithoutKeyFailsFast() {
        YesCaptchaClient client = new YesCaptchaClient("", YesCaptchaClient.DEFAULT_BASE);
        try {
            client.solveImage(new byte[]{1, 2, 3}, "https://auth.meta.com/");
            throw new AssertionError("expected IOException");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("未配置"));
        }
    }
}
