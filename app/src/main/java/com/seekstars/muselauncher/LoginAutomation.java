package com.seekstars.muselauncher;

import org.json.JSONObject;

/** 登录页/数字验证码自动填充脚本生成器（纯 Java，便于单元测试）。 */
public final class LoginAutomation {

    private LoginAutomation() {
    }

    /** 返回注入登录页的脚本；没有可用凭据时返回空串。 */
    public static String buildFillScript(Account account) {
        if (account == null) return "";
        String email = account.email == null ? "" : account.email.trim();
        String password = account.password == null ? "" : account.password;
        String code = account.totpSecret == null || account.totpSecret.isEmpty()
                ? "" : TotpHelper.currentCode(account.totpSecret);
        if (email.isEmpty() && password.isEmpty() && code.isEmpty()) return "";

        String qEmail = JSONObject.quote(email);
        String qPassword = JSONObject.quote(password);
        String qCode = JSONObject.quote(code);
        return "(function(){\n"
                + "  if (window.__museAutoFillStarted) return 'started';\n"
                + "  window.__museAutoFillStarted = true;\n"
                + "  var email = " + qEmail + ", password = " + qPassword + ", code = " + qCode + ";\n"
                + "  var deadline = Date.now() + 30000;\n"
                + "  var clicked = false;\n"
                + "  function visible(el) { return !!el && !!(el.offsetWidth || el.offsetHeight || el.getClientRects().length); }\n"
                + "  function setValue(el, value) {\n"
                + "    if (!el || !value || el.value === value) return false;\n"
                + "    try {\n"
                + "      var desc = Object.getOwnPropertyDescriptor(Object.getPrototypeOf(el), 'value');\n"
                + "      if (desc && desc.set) desc.set.call(el, value); else el.value = value;\n"
                + "    } catch (e) { el.value = value; }\n"
                + "    el.dispatchEvent(new Event('input', {bubbles: true}));\n"
                + "    el.dispatchEvent(new Event('change', {bubbles: true}));\n"
                + "    return true;\n"
                + "  }\n"
                + "  function clickNext() {\n"
                + "    if (clicked) return false;\n"
                + "    var nodes = document.querySelectorAll('button, [role=\"button\"], input[type=\"submit\"]');\n"
                + "    for (var i = 0; i < nodes.length; i++) {\n"
                + "      var n = nodes[i];\n"
                + "      if (!visible(n) || n.disabled) continue;\n"
                + "      var text = String(n.innerText || n.value || n.getAttribute('aria-label') || '').trim();\n"
                + "      if (/^(continue|next|log in|login|sign in|submit|verify|confirm|继续|下一步|登录|提交|验证)$/i.test(text)) {\n"
                + "        n.click(); clicked = true; return true;\n"
                + "      }\n"
                + "    }\n"
                + "    return false;\n"
                + "  }\n"
                + "  var timer = setInterval(function() {\n"
                + "    if (Date.now() > deadline) { clearInterval(timer); return; }\n"
                + "    if (!document.body) return;\n"
                + "    if (email) {\n"
                + "      var e = document.querySelector('input[type=\"email\"], input[name*=\"email\" i], input[autocomplete=\"username\"], input[placeholder*=\"email\" i], input[placeholder*=\"邮箱\"]');\n"
                + "      if (visible(e) && !e.value) { setValue(e, email); if (clickNext()) return; }\n"
                + "    }\n"
                + "    if (password) {\n"
                + "      var p = document.querySelector('input[type=\"password\"]');\n"
                + "      if (visible(p) && !p.value) { setValue(p, password); if (clickNext()) return; }\n"
                + "    }\n"
                + "    if (code) {\n"
                + "      var cs = document.querySelectorAll('input[autocomplete=\"one-time-code\"], input[inputmode=\"numeric\"], input[name*=\"code\" i], input[name*=\"otp\" i], input[placeholder*=\"code\" i], input[placeholder*=\"验证码\"]');\n"
                + "      var filled = false;\n"
                + "      if (cs.length > 1 && code.length === cs.length) {\n"
                + "        for (var j = 0; j < cs.length; j++) { if (visible(cs[j]) && !cs[j].value) { setValue(cs[j], code.charAt(j)); filled = true; } }\n"
                + "      } else if (cs.length > 0 && visible(cs[0]) && !cs[0].value) {\n"
                + "        setValue(cs[0], code); filled = true;\n"
                + "      }\n"
                + "      if (filled && clickNext()) return;\n"
                + "    }\n"
                + "  }, 800);\n"
                + "  return 'armed';\n"
                + "})()";
    }
}
