package com.seekstars.muselauncher;

import org.json.JSONObject;

/** 验证码助手 JS 构造器（图片/数字验证码、reCAPTCHA），纯 Java。 */
public final class CaptchaAutomation {

    private CaptchaAutomation() {
    }

    /** 查找当前页面里的 tfbimage / captcha 图片地址；找不到返回空串。 */
    public static String buildFindImageScript() {
        return "(function(){var a=document.querySelectorAll('img');"
                + "for(var i=0;i<a.length;i++){var s=a[i].src||'';"
                + "if(/tfbimage|\\/captcha\\//i.test(s)&&a[i].offsetWidth>0)return s;}return '';})()";
    }

    /** 查找 reCAPTCHA siteKey；返回 siteKey|pageUrl，找不到返回空串。 */
    public static String buildFindRecaptchaScript() {
        return "(function(){var e=document.querySelector('[data-sitekey]');"
                + "if(e&&e.getAttribute('data-sitekey'))return e.getAttribute('data-sitekey')+'|'+location.href;"
                + "var f=document.querySelectorAll('iframe[src*=\"recaptcha\"]');"
                + "for(var i=0;i<f.length;i++){var m=/[?&]k=([^&]+)/.exec(f[i].src||'');"
                + "if(m)return decodeURIComponent(m[1])+'|'+location.href;}return '';})()";
    }

    /** 把 YesCaptcha 返回的数字/文字答案填入当前验证码输入框并提交。 */
    public static String buildFillImageAnswerScript(String answer) {
        String qAnswer = JSONObject.quote(answer == null ? "" : answer.trim());
        return "(function(){var answer=" + qAnswer + ";if(!answer)return 'empty';"
                + "function visible(e){return !!e&&!!(e.offsetWidth||e.offsetHeight||e.getClientRects().length);}"
                + "function setValue(e,v){try{var d=Object.getOwnPropertyDescriptor(Object.getPrototypeOf(e),'value');"
                + "if(d&&d.set)d.set.call(e,v);else e.value=v;}catch(x){e.value=v;}"
                + "e.dispatchEvent(new Event('input',{bubbles:true}));e.dispatchEvent(new Event('change',{bubbles:true}));}"
                + "function clickNext(){var n=document.querySelectorAll('button,[role=\"button\"],input[type=\"submit\"]');"
                + "for(var i=0;i<n.length;i++){if(!visible(n[i])||n[i].disabled)continue;"
                + "var t=String(n[i].innerText||n[i].value||n[i].getAttribute('aria-label')||'').trim();"
                + "if(/^(continue|next|submit|verify|confirm|check|继续|下一步|提交|验证|确定)$/i.test(t)){n[i].click();return true;}}"
                + "return false;}"
                + "var inputs=document.querySelectorAll('input');var target=null;"
                + "for(var i=0;i<inputs.length;i++){var e=inputs[i];if(!visible(e))continue;var type=(e.type||'text').toLowerCase();"
                + "if(type==='password'||type==='email'||type==='hidden'||type==='checkbox'||type==='radio'||type==='file')continue;"
                + "var hint=((e.name||'')+' '+(e.id||'')+' '+(e.placeholder||'')+' '+(e.getAttribute('aria-label')||'')).toLowerCase();"
                + "if(/captcha|code|otp|验证码|数字/.test(hint)){target=e;break;}if(!target&&(type==='text'||type==='tel'||type==='number'))target=e;}"
                + "if(!target)return 'no-input';setValue(target,answer);clickNext();return 'filled';})()";
    }

    /** 把 reCAPTCHA token 注入页面隐藏域，并派发 change 事件。 */
    public static String buildFillRecaptchaTokenScript(String token) {
        String qToken = JSONObject.quote(token == null ? "" : token.trim());
        return "(function(){var token=" + qToken + ";if(!token)return 'empty';"
                + "var areas=document.querySelectorAll('textarea[name=\"g-recaptcha-response\"],#g-recaptcha-response');"
                + "if(!areas.length)return 'no-field';"
                + "for(var i=0;i<areas.length;i++){areas[i].value=token;areas[i].style.display='block';"
                + "areas[i].dispatchEvent(new Event('input',{bubbles:true}));areas[i].dispatchEvent(new Event('change',{bubbles:true}));}"
                + "var n=document.querySelectorAll('button,[role=\"button\"],input[type=\"submit\"]');"
                + "for(var j=0;j<n.length;j++){if(n[j].offsetWidth===0||n[j].disabled)continue;"
                + "var t=String(n[j].innerText||n[j].value||n[j].getAttribute('aria-label')||'').trim();"
                + "if(/^(continue|next|submit|verify|confirm|check|继续|下一步|提交|验证|确定)$/i.test(t)){n[j].click();break;}}"
                + "return 'filled';})()";
    }
}
