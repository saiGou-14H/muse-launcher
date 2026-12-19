package com.seekstars.muselauncher;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;

/** 2FA 文本导入、账号加密落盘与 TOTP 生成（纯 JVM 测试）。 */
public class TwoFactorImportTest {

    private static final String SECRET = "JBSWY3DPEHPK3PXP";
    private static final String OTHER_SECRET = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ";

    @Test
    public void parse_emailPasswordTotp() {
        TwoFactorImport.Result result = TwoFactorImport.parse(
                "\uFEFFA@Example.test----Pass123!----" + SECRET + "\r\n"
                        + "b@example.test----Pass456!----" + OTHER_SECRET + "\n");
        assertEquals(2, result.accounts.size());
        assertEquals(2, result.total);
        assertEquals(0, result.skipped);
        Account a = result.accounts.get(0);
        assertEquals("a@example.test", a.name);
        assertEquals("a@example.test", a.email);
        assertEquals("Pass123!", a.password);
        assertEquals(SECRET, a.totpSecret);
        assertEquals("A", a.avatar);
    }

    @Test
    public void parse_acceptsTwoPartAndSkipsInvalidOrDuplicate() {
        TwoFactorImport.Result result = TwoFactorImport.parse(
                "# comment\n"
                        + "\n"
                        + "first@example.test----pw1----" + SECRET + "\n"
                        + "not-an-email----pw----" + SECRET + "\n"
                        + "bad@example.test----pw----NOT-BASE32\n"
                        + "first@example.test----pw2----" + OTHER_SECRET + "\n"
                        + "two@example.test----pw-only\n");
        assertEquals(2, result.accounts.size());
        assertEquals(5, result.total);
        assertEquals(3, result.skipped);
        assertEquals(1, result.duplicates);
        assertEquals("pw2", result.accounts.get(0).password);
        assertEquals(OTHER_SECRET, result.accounts.get(0).totpSecret);
        assertEquals("", result.accounts.get(1).totpSecret);
    }

    @Test
    public void parse_rejectsMissingSeparator() {
        TwoFactorImport.Result result = TwoFactorImport.parse("user@example.test Pass");
        assertTrue(result.accounts.isEmpty());
        assertEquals(1, result.total);
        assertEquals(1, result.skipped);
    }

    @Test
    public void totp_matchesRfc6238Vector() {
        assertEquals("287082", TotpHelper.generate(OTHER_SECRET, 59L));
        assertEquals("081804", TotpHelper.generate(OTHER_SECRET, 1111111109L));
        assertEquals("94287082", TotpHelper.generate(OTHER_SECRET, 59L, 8));
        assertEquals("07081804", TotpHelper.generate(OTHER_SECRET, 1111111109L, 8));
        assertEquals("82", TotpHelper.generate(OTHER_SECRET, 59L, 2));
        assertEquals("094287082", TotpHelper.generate(OTHER_SECRET, 59L, 12));
        assertTrue(TotpHelper.isValidSecret(OTHER_SECRET));
        assertFalse(TotpHelper.isValidSecret("NOT-BASE32"));
    }

    @Test
    public void totp_normalizesUriAndLowercase() {
        assertEquals(SECRET, TotpHelper.normalizeSecret(
                "otpauth://totp/Muse:user@example.test?secret=jbswy3dpehpk3pxp&issuer=Muse"));
        assertEquals(SECRET, TotpHelper.normalizeSecret("jbsw y3dp-ehpk 3pxp"));
    }

    @Test
    public void store_importByEmailEncryptsSecretsAndUpdatesInPlace() throws Exception {
        AccountsStoreTest.FakeKv kv = new AccountsStoreTest.FakeKv();
        ProxyCrypto crypto = new ProxyCrypto(new ProxyCrypto.MemoryKeyProvider());
        AccountsStore store = new AccountsStore(kv, crypto);

        TwoFactorImport.Result first = TwoFactorImport.parse(
                "A@Example.test----FirstPass!----" + SECRET + "\n");
        AccountsStore.TwoFactorImportSummary added =
                store.importTwoFactorAccounts(first.accounts);
        assertEquals(1, added.added);
        assertEquals(0, added.updated);
        assertEquals(1, store.all().size());

        String persisted = kv.getString("list", "");
        assertFalse("password must not be plaintext on disk", persisted.contains("FirstPass!"));
        assertFalse("TOTP secret must not be plaintext on disk", persisted.contains(SECRET));
        assertTrue("secrets use existing encrypted envelope", persisted.contains("ENC1:"));

        TwoFactorImport.Result second = TwoFactorImport.parse(
                "a@example.test----SecondPass!----" + OTHER_SECRET + "\n");
        AccountsStore.TwoFactorImportSummary updated =
                store.importTwoFactorAccounts(second.accounts);
        assertEquals(0, updated.added);
        assertEquals(1, updated.updated);
        assertEquals(1, store.all().size());

        AccountsStore reloaded = new AccountsStore(kv, crypto);
        Account a = reloaded.findByEmail("A@EXAMPLE.TEST");
        assertNotNull(a);
        assertEquals("SecondPass!", a.password);
        assertEquals(OTHER_SECRET, a.totpSecret);
        assertEquals("a@example.test", a.name);
    }

    @Test
    public void store_importPreservesExistingNameProxyAndTags() throws Exception {
        AccountsStoreTest.FakeKv kv = new AccountsStoreTest.FakeKv();
        ProxyCrypto crypto = new ProxyCrypto(new ProxyCrypto.MemoryKeyProvider());
        AccountsStore store = new AccountsStore(kv, crypto);
        Account existing = store.addDefault();
        existing.name = "我的账号";
        existing.email = "same@example.test";
        existing.proxy = "http://127.0.0.1:7890";
        existing.tags.add("主力");
        store.save();

        TwoFactorImport.Result result = TwoFactorImport.parse(
                "same@example.test----NewPass!----" + SECRET + "\n");
        AccountsStore.TwoFactorImportSummary summary =
                store.importTwoFactorAccounts(result.accounts);
        assertEquals(0, summary.added);
        assertEquals(1, summary.updated);
        assertEquals(1, store.all().size());
        assertEquals("我的账号", store.findById(existing.id).name);
        assertEquals("http://127.0.0.1:7890", store.findById(existing.id).proxy);
        assertEquals("主力", store.findById(existing.id).tags.get(0));
        assertEquals("NewPass!", store.findById(existing.id).password);
    }

    @Test
    public void backup_stripsOrIncludes2faCredentials() {
        Account a = new Account(1, "a@example.test");
        a.email = "a@example.test";
        a.password = "Pass123!";
        a.totpSecret = SECRET;

        String stripped = AccountBackup.exportJson(Arrays.asList(a));
        assertNotNull(stripped);
        assertFalse(stripped.contains("Pass123!"));
        assertFalse(stripped.contains(SECRET));
        Account strippedBack = AccountBackup.parseImport(stripped).get(0);
        assertEquals("a@example.test", strippedBack.email);
        assertEquals("", strippedBack.password);
        assertEquals("", strippedBack.totpSecret);

        String full = AccountBackup.exportJson(Arrays.asList(a), true);
        assertTrue(full.contains("Pass123!"));
        assertTrue(full.contains(SECRET));
        Account fullBack = AccountBackup.parseImport(full).get(0);
        assertEquals("Pass123!", fullBack.password);
        assertEquals(SECRET, fullBack.totpSecret);
    }
}
