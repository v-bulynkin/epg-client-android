package bva.epg;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * Тонкий клиент JSON-API epg-web поверх HttpURLConnection.
 *
 * Базовый URL нормализуется: если схемы нет — добавляется http://,
 * затем гарантируется завершающий слэш, после чего приписывается
 * путь вида "api/channels". Так поддерживаются и корневое размещение
 * (http://host:8123), и подпуть (http://host/epg).
 */
final class Api {

    /** Ошибка уровня HTTP или сети. code=0 — сетевая проблема. */
    static final class ApiException extends Exception {
        final int code;
        ApiException(int code, String message) {
            super(message);
            this.code = code;
        }
    }

    /** «Сырой» ответ: код, тело и Set-Cookie заголовки (нужны при входе). */
    static final class Resp {
        final int code;
        final String body;
        final List<String> setCookies;
        Resp(int code, String body, List<String> setCookies) {
            this.code = code;
            this.body = body;
            this.setCookies = setCookies;
        }
    }

    private final Store store;

    Api(Store store) {
        this.store = store;
    }

    /** http://host или http://host/ → http://host/ (со слэшем на конце). */
    static String normalizeBase(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.isEmpty()) return "";
        if (!s.startsWith("http://") && !s.startsWith("https://")) {
            s = "http://" + s;
        }
        while (s.endsWith("/") && s.length() > 1) {
            s = s.substring(0, s.length() - 1);
        }
        return s + "/";
    }

    String base() {
        String b = normalizeBase(store.server());
        if (b.isEmpty()) {
            throw new IllegalStateException("сервер не задан");
        }
        return b;
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, StandardCharsets.UTF_8.name());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** URL: base + path (+ ?query из params, если непусто). */
    String url(String path, Map<String, String> params) {
        StringBuilder u = new StringBuilder(base()).append(path);
        if (params != null && !params.isEmpty()) {
            StringBuilder q = new StringBuilder();
            for (Map.Entry<String, String> e : params.entrySet()) {
                if (e.getValue() == null) continue;
                if (q.length() > 0) q.append('&');
                q.append(enc(e.getKey())).append('=').append(enc(e.getValue()));
            }
            if (q.length() > 0) u.append('?').append(q);
        }
        return u.toString();
    }

    private HttpURLConnection open(String method, String url, String jsonBody) throws IOException {
        HttpURLConnection con = (HttpURLConnection) new URL(url).openConnection();
        con.setRequestMethod(method);
        con.setConnectTimeout(10_000);
        con.setReadTimeout(30_000);
        con.setRequestProperty("Accept", "application/json");
        String token = store.token();
        if (token != null && !token.isEmpty()) {
            con.setRequestProperty("Cookie", "epg_sess=" + token);
        }
        if (jsonBody != null) {
            con.setDoOutput(true);
            con.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            try (OutputStream os = con.getOutputStream()) {
                os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
            }
        }
        return con;
    }

    private static String read(HttpURLConnection con) {
        try (InputStream in = con.getResponseCode() >= 400 ? con.getErrorStream() : con.getInputStream()) {
            if (in == null) return "";
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int n;
            while ((n = in.read(chunk)) > 0) buf.write(chunk, 0, n);
            return new String(buf.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    /**
     * GET и возвращает тело ответа как байты (для логотипов каналов).
     * Отправляет cookie сессии — при AUTH_REQUIRED=1 эндпоинт api/logo
     * тоже закрыт авторизацией. При ошибке возвращает null.
     */
    byte[] fetchBytes(String path, Map<String, String> params) {
        try {
            HttpURLConnection con = open("GET", url(path, params), null);
            try {
                int code = con.getResponseCode();
                if (code < 200 || code >= 300) return null;
                try (InputStream in = con.getInputStream()) {
                    ByteArrayOutputStream buf = new ByteArrayOutputStream();
                    byte[] chunk = new byte[8192];
                    int n;
                    while ((n = in.read(chunk)) > 0) buf.write(chunk, 0, n);
                    return buf.toByteArray();
                }
            } finally {
                con.disconnect();
            }
        } catch (IOException e) {
            return null;
        }
    }

    /**
     * Запрос без проверки кода: возвращаетResp при любом HTTP-статусе.
     * Сетевые ошибки обёрнуты в ApiException с кодом 0.
     */
    Resp raw(String method, String path, Map<String, String> params, String jsonBody) throws ApiException {
        try {
            HttpURLConnection con = open(method, url(path, params), jsonBody);
            int code;
            String body;
            List<String> cookies;
            try {
                con.connect();
                code = con.getResponseCode();
                body = read(con);
                cookies = headerValues(con, "Set-Cookie");
            } finally {
                con.disconnect();
            }
            return new Resp(code, body, cookies);
        } catch (SocketTimeoutException e) {
            throw new ApiException(0, "Сервер не отвечает. Проверьте адрес и подключение");
        } catch (InterruptedIOException e) {
            throw new ApiException(0, "Таймаут запроса к серверу");
        } catch (IOException e) {
            throw new ApiException(0, "Не удалось соединиться: " + shortMsg(e));
        }
    }

    private static List<String> headerValues(HttpURLConnection con, String name) {
        // Имена заголовков в ответе могут прийти в любом регистре
        // (uvicorn/h11 отдаёт их в нижнем регистре: set-cookie),
        // поэтому ищем без учёта регистра.
        List<String> v = con.getHeaderFields().get(name);
        if (v != null) return v;
        for (Map.Entry<String, List<String>> e : con.getHeaderFields().entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(name)) return e.getValue();
        }
        return List.of();
    }

    /**
     * Вход: POST api/login {login,password}. При успехе сохраняет
     * сессию (epg_sess из Set-Cookie) и учётные данные для тихого
     * повторного входа. Возвращает имя пользователя.
     */
    String login(String login, String password) throws ApiException {
        String body;
        try {
            org.json.JSONObject j = new org.json.JSONObject();
            j.put("login", login);
            j.put("password", password);
            body = j.toString();
        } catch (Exception e) {
            throw new ApiException(0, "Некорректные учётные данные");
        }
        Resp r = raw("POST", "api/login", null, body);
        if (r.code == 200) {
            String token = sessionFromCookies(r.setCookies);
            String user = "";
            try {
                user = new org.json.JSONObject(r.body).optString("user", "");
            } catch (Exception ignored) { }
            store.session(user, token == null ? "" : token);
            store.creds(login, password);
            return user;
        }
        throw new ApiException(r.code, friendlyError(r.code, r.body));
    }

    /**
     * Запрос с проверкой кода: 2xx → тело как есть, иначе ApiException
     * с кодом HTTP и текстом из {"detail": "..."}.
     */
    String call(String method, String path, Map<String, String> params, String jsonBody) throws ApiException {
        Resp r = raw(method, path, params, jsonBody);
        if (r.code >= 200 && r.code < 300) return r.body;
        throw new ApiException(r.code, friendlyError(r.code, r.body));
    }

    private static String shortMsg(IOException e) {
        String m = e.getMessage();
        return m == null || m.isEmpty() ? e.getClass().getSimpleName() : m;
    }

    /** Код → человеческий текст для статуса в интерфейсе. */
    static String friendlyError(int code, String body) {
        if (code == 401) return "Нужен вход: укажите логин и пароль в настройках";
        if (code == 403) return "Доступ запрещён";
        if (code == 429) return "Слишком много попыток входа — подождите";
        if (code == 503) return "База ещё загружается, повторите чуть позже";
        if (code == 0) return "Нет связи с сервером";
        String detail = detailOf(body);
        if (detail != null && !detail.isEmpty()) return detail;
        return "Ошибка сервера (HTTP " + code + ")";
    }

    /** Достаёт {"detail": "..."} из тела ответа, иначе null. */
    static String detailOf(String body) {
        if (body == null) return null;
        int i = body.indexOf("\"detail\"");
        if (i < 0) return null;
        int c = body.indexOf(':', i);
        if (c < 0) return null;
        int q1 = body.indexOf('"', c);
        int q2 = body.indexOf('"', q1 + 1);
        if (q1 < 0 || q2 < 0 || q2 <= q1) return null;
        return body.substring(q1 + 1, q2);
    }

    /** Значение cookie epg_sess из заголовка Set-Cookie (до первой «;»). */
    static String sessionFromCookies(List<String> setCookies) {
        for (String c : setCookies) {
            if (c == null) continue;
            int i = c.indexOf("epg_sess=");
            if (i < 0) continue;
            int start = i + "epg_sess=".length();
            int end = c.indexOf(';', start);
            String v = end < 0 ? c.substring(start) : c.substring(start, end);
            if (!v.isEmpty()) return v;
        }
        return null;
    }
}