package bva.epg;

import android.content.Context;
import android.content.SharedPreferences;

/** Хранилище: адрес сервера, учётные данные, токен сессии. */
final class Store {

    private static final String FILE = "epg";
    private static final String K_SERVER = "server";
    private static final String K_LOGIN = "login";
    private static final String K_PASSWORD = "password";
    private static final String K_USER = "user";
    private static final String K_TOKEN = "token";

    private final SharedPreferences sp;

    Store(Context ctx) {
        sp = ctx.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    String server() { return sp.getString(K_SERVER, ""); }
    void server(String v) { sp.edit().putString(K_SERVER, v).apply(); }

    String login() { return sp.getString(K_LOGIN, ""); }
    String password() { return sp.getString(K_PASSWORD, ""); }
    boolean hasCreds() { return !login().isEmpty() && !password().isEmpty(); }

    void creds(String login, String password) {
        sp.edit().putString(K_LOGIN, login).putString(K_PASSWORD, password).apply();
    }

    String user() { return sp.getString(K_USER, ""); }
    String token() { return sp.getString(K_TOKEN, ""); }

    void session(String user, String token) {
        sp.edit().putString(K_USER, user).putString(K_TOKEN, token).apply();
    }

    void clearSession() {
        sp.edit().remove(K_USER).remove(K_TOKEN).apply();
    }

    void forgetCreds() {
        sp.edit().remove(K_LOGIN).remove(K_PASSWORD).remove(K_USER).remove(K_TOKEN).apply();
    }
}