package cn.iocoder.yudao.module.marketing.channel.real;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;

/** 真实触达通道共用：JDK HttpClient 发送（超时 / 网络错误转成说明文字，不带 URL 以免查询串里的密钥进日志）、摘要与 HMAC、手机号格式 */
final class TouchHttp {

    private TouchHttp() {
    }

    /** 发送结果：status = -1 表示超时 / 网络错误（error 为说明） */
    record Response(int status, String body, String error) {
        boolean failed() {
            return status < 0;
        }
    }

    static HttpClient client(int timeoutMillis) {
        return HttpClient.newBuilder().connectTimeout(Duration.ofMillis(timeoutMillis)).build();
    }

    static Response send(HttpClient http, HttpRequest request) {
        try {
            HttpResponse<String> r = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return new Response(r.statusCode(), r.body(), null);
        } catch (HttpTimeoutException e) {
            return new Response(-1, null, "请求超时");
        } catch (IOException e) {
            return new Response(-1, null, "网络错误：" + e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Response(-1, null, "请求被中断");
        }
    }

    static String sha256Hex(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static byte[] hmac(String alg, byte[] key, String msg) {
        try {
            Mac mac = Mac.getInstance(alg);
            mac.init(new SecretKeySpec(key, alg));
            return mac.doFinal(msg.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 规范化手机号（"区号-号码"，见 MobileCrypto）拆成 [区号, 号码]；不合法返回 null。没有区号的 11 位 1 开头号码按中国大陆 */
    static String[] splitMobile(String normalized) {
        if (normalized == null) {
            return null;
        }
        String s = normalized.trim().replace(" ", "");
        if (s.startsWith("+")) {
            s = s.substring(1);
        }
        String cc;
        String number;
        int dash = s.indexOf('-');
        if (dash > 0) {
            cc = s.substring(0, dash);
            number = s.substring(dash + 1);
        } else if (s.length() == 11 && s.startsWith("1")) {
            cc = "86";
            number = s;
        } else {
            return null;
        }
        if (!cc.matches("\\d{1,4}") || !number.matches("\\d{4,15}")) {
            return null;
        }
        return new String[]{cc, number};
    }

    static void require(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " 未配置");
        }
    }

}
