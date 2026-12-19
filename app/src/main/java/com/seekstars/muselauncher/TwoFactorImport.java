package com.seekstars.muselauncher;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 2FA 文本批量导入（纯 Java，可单元测试）。
 *
 * 格式与 muse-reg-tool 的 email_password_totp 导出一致：
 *   邮箱----密码----2FA Secret
 * 一行一个；同时兼容没有 TOTP 的「邮箱----密码」行。
 * 解析结果只在内存中，不写日志；落盘加密由 AccountsStore 负责。
 */
public final class TwoFactorImport {

    private static final Pattern EMAIL = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");

    private TwoFactorImport() {
    }

    public static final class Result {
        public final List<Account> accounts;
        public final int total;
        public final int skipped;
        public final int duplicates;

        Result(List<Account> accounts, int total, int skipped, int duplicates) {
            this.accounts = accounts;
            this.total = total;
            this.skipped = skipped;
            this.duplicates = duplicates;
        }
    }

    /** 解析文本，返回去重后的账号列表（同邮箱后出现的行覆盖前面的）。 */
    public static Result parse(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return new Result(new ArrayList<>(), 0, 0, 0);
        }
        String text = raw;
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') text = text.substring(1);
        Map<String, Account> unique = new LinkedHashMap<>();
        int total = 0;
        int duplicates = 0;
        for (String line : text.split("\\r\\n|\\n|\\r")) {
            String value = line.trim();
            if (value.isEmpty() || value.startsWith("#")) continue;
            total++;
            Account account = parseLine(value);
            if (account == null) continue;
            if (unique.containsKey(account.email)) {
                duplicates++;
            }
            unique.put(account.email, account);
        }
        List<Account> accounts = new ArrayList<>(unique.values());
        return new Result(accounts, total, total - accounts.size(), duplicates);
    }

    /** 解析一行；无效返回 null。 */
    static Account parseLine(String line) {
        if (line == null) return null;
        int first = line.indexOf("----");
        if (first <= 0) return null;
        int second = line.indexOf("----", first + 4);
        String email = line.substring(0, first).trim().toLowerCase(Locale.ROOT);
        String password = second >= 0
                ? line.substring(first + 4, second).trim()
                : line.substring(first + 4).trim();
        String secret = second >= 0 ? line.substring(second + 4).trim() : "";
        if (!EMAIL.matcher(email).matches()) return null;
        if (password.isEmpty() && secret.isEmpty()) return null;
        if (!secret.isEmpty()) {
            String normalized = TotpHelper.normalizeSecret(secret);
            if (!TotpHelper.isValidSecret(normalized)) return null;
            secret = normalized;
        }
        Account account = new Account(0, email);
        account.email = email;
        account.password = password;
        account.totpSecret = secret;
        account.avatar = email.substring(0, 1).toUpperCase(Locale.ROOT);
        return account;
    }
}
