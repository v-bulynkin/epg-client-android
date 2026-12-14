package bva.epg;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Главный экран: поиск каналов, фильтр по категории, избранное.
 * Строки списка открывают ProgrammeActivity с программой канала.
 */
public class MainActivity extends Activity {

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService bg = Executors.newSingleThreadExecutor();

    private Store store;
    private Api api;

    private EditText searchEdit;
    private TextView catBtn, catClear, searchClear, favBtn, statusText, emptyText;
    private ListView list;
    private ChannelAdapter adapter;

    private String category = null;   // null = все категории
    private boolean favOnly = false;
    private boolean retryPending = false;

    private final Runnable searchJob = new Runnable() {
        @Override public void run() { loadChannels(); }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        applyLogoTitle();

        store = new Store(this);
        api = new Api(store);

        searchEdit = findViewById(R.id.search);
        catBtn = findViewById(R.id.catBtn);
        catClear = findViewById(R.id.catClear);
        searchClear = findViewById(R.id.searchClear);
        favBtn = findViewById(R.id.favBtn);
        statusText = findViewById(R.id.status);
        emptyText = findViewById(R.id.empty);
        list = findViewById(R.id.list);

        adapter = new ChannelAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, v, position, id) ->
                openProgramme(adapter.getItem(position)));

        searchEdit.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable s) {
                searchClear.setVisibility(s.length() > 0 ? View.VISIBLE : View.GONE);
                main.removeCallbacks(searchJob);
                main.postDelayed(searchJob, 400); // дребезг ввода
            }
        });

        catBtn.setOnClickListener(v -> showCategoryDialog());
        catClear.setOnClickListener(v -> {
            category = null;
            updateCatChip();
            loadChannels();
        });
        searchClear.setOnClickListener(v -> {
            searchEdit.setText(""); // TextWatcher скроет кнопку сам
            main.removeCallbacks(searchJob);
            loadChannels();
        });
        favBtn.setOnClickListener(v -> toggleFavFilter());

        updateFavBtn();
        updateCatChip();

        if (store.server().isEmpty()) {
            showSettingsDialog(true);
        } else {
            loadChannels();
        }
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        bg.shutdownNow();
        super.onDestroy();
    }

    // ------------------------------------------------------------------
    // Загрузка каналов
    // ------------------------------------------------------------------

    private void loadChannels() {
        if (store.server().isEmpty()) return;
        if (favOnly && !store.hasCreds()) {
            // сервер при fav=1 без cookie молча отдаёт пусто — вход нужен сами
            favOnly = false;
            updateFavBtn();
            showLoginDialog(() -> { favOnly = true; updateFavBtn(); loadChannels(); });
            return;
        }
        setStatus("Загрузка…", false);
        Map<String, String> params = new LinkedHashMap<>();
        params.put("q", searchEdit.getText().toString().trim());
        if (category != null) params.put("category", category);
        if (favOnly) params.put("fav", "1");
        params.put("limit", "2000");
        bg.execute(() -> {
            try {
                JSONObject r = new JSONObject(api.call("GET", "api/channels", params, null));
                JSONArray items = r.getJSONArray("items");
                List<JSONObject> copy = new ArrayList<>();
                for (int i = 0; i < items.length(); i++) copy.add(items.getJSONObject(i));
                int total = r.optInt("total", copy.size());
                main.post(() -> {
                    adapter.setItems(copy);
                    hideEmpty();
                    setStatus(copy.isEmpty() ? "Ничего не найдено" : "Каналов: " + total, false);
                });
            } catch (Api.ApiException e) {
                handleError(e);
            } catch (Exception e) {
                handleError(new Api.ApiException(0, "Некорректный ответ сервера"));
            }
        });
    }

    private void handleError(Api.ApiException e) {
        if (e.code == 401) {
            if (store.hasCreds()) {
                setStatus("Обновляю вход…", false);
                bg.execute(() -> {
                    try {
                        api.login(store.login(), store.password());
                        main.post(this::loadChannels);
                    } catch (Api.ApiException ex) {
                        store.forgetCreds();
                        main.post(() -> showLoginDialog(this::loadChannels));
                    }
                });
            } else {
                setStatus("Нужен вход", true);
                showLoginDialog(this::loadChannels);
            }
            return;
        }
        if (e.code == 503) {
            setStatus("Программа ещё загружается…", false);
            scheduleRetry();
            return;
        }
        String msg = e.getMessage() == null ? "Ошибка" : e.getMessage();
        setStatus(msg, true);
        main.post(() -> showEmpty(msg));
    }

    private void scheduleRetry() {
        if (retryPending) return;
        retryPending = true;
        main.postDelayed(() -> {
            retryPending = false;
            if (!isFinishing() && !isDestroyed()) loadChannels();
        }, 5000);
    }

    private void setStatus(String text, boolean error) {
        statusText.setText(text);
        statusText.setTextColor(error ? getColor(R.color.err) : getColor(R.color.muted));
    }

    private void showEmpty(String message) {
        emptyText.setText(message == null || message.isEmpty() ? "Пусто" : message);
        emptyText.setVisibility(View.VISIBLE);
    }

    private void hideEmpty() {
        emptyText.setVisibility(View.GONE);
    }

    // ------------------------------------------------------------------
    // Категории
    // ------------------------------------------------------------------

    private void showCategoryDialog() {
        if (store.server().isEmpty()) { showSettingsDialog(true); return; }
        setStatus("Загрузка категорий…", false);
        bg.execute(() -> {
            try {
                Map<String, String> cp = new LinkedHashMap<>();
                cp.put("limit", "2000");
                JSONArray cats = new JSONArray(api.call("GET", "api/categories", cp, null));
                final String[] names = new String[cats.length() + 1];
                names[0] = "Все категории";
                for (int i = 0; i < cats.length(); i++) {
                    JSONObject c = cats.getJSONObject(i);
                    names[i + 1] = c.optString("name", "?") + "  (" + c.optInt("channels", 0) + ")";
                }
                main.post(() -> new AlertDialog.Builder(this)
                        .setTitle("Категории")
                        .setItems(names, (d, which) -> {
                            category = which == 0 ? null : names[which]
                                    .substring(0, names[which].lastIndexOf("  ("));
                            updateCatChip();
                            loadChannels();
                        })
                        .setNegativeButton("Закрыть", null)
                        .show());
                setStatus("", false);
            } catch (Api.ApiException e) {
                main.post(() -> setStatus(e.getMessage(), true));
            } catch (Exception e) {
                main.post(() -> setStatus("Некорректный ответ сервера", true));
            }
        });
    }

    private void updateCatChip() {
        if (category == null) {
            catBtn.setText("Категории");
            catBtn.setBackgroundResource(R.drawable.chip);
            catClear.setVisibility(View.GONE);
        } else {
            catBtn.setText(category);
            catBtn.setBackgroundResource(R.drawable.chip_active);
            catClear.setVisibility(View.VISIBLE); // сброс одним кликом
        }
    }

    // ------------------------------------------------------------------
    // Избранное
    // ------------------------------------------------------------------

    private void toggleFavFilter() {
        if (!favOnly) {
            // Включение фильтра избранного: сервер при fav=1 без валидной
            // сессии молча отдаёт пусто (200, а не 401), поэтому сначала
            // гарантируем вход — иначе список всегда пуст.
            ensureLoggedIn(() -> { favOnly = true; updateFavBtn(); loadChannels(); });
            return;
        }
        favOnly = false;
        updateFavBtn();
        loadChannels();
    }

    /**
     * Единый шлюз авторизации: перед показом избранного гарантирует
     * активную сессию. Если сессии нет — пытается войти по сохранённым
     * учётным данным, иначе показывает диалог входа.
     */
    private void ensureLoggedIn(Runnable onOk) {
        bg.execute(() -> {
            try {
                org.json.JSONObject me = new org.json.JSONObject(api.call("GET", "api/me", null, null));
                String user = me.isNull("user") ? "" : me.optString("user", "");
                if (!user.isEmpty()) {
                    main.post(onOk);
                    return;
                }
            } catch (Exception ignored) { }
            if (store.hasCreds()) {
                try {
                    api.login(store.login(), store.password());
                    main.post(onOk);
                    return;
                } catch (Api.ApiException e) {
                    if (e.code != 0) store.forgetCreds(); // при сетевом сбое учётку не стираем
                }
            }
            main.post(() -> showLoginDialog(onOk));
        });
    }

    private void updateFavBtn() {
        favBtn.setText(favOnly ? "★" : "☆");
        favBtn.setTextColor(favOnly ? getColor(R.color.gold) : getColor(R.color.muted));
        favBtn.setBackgroundResource(favOnly ? R.drawable.chip_active : R.drawable.chip);
    }

    private void toggleStar(JSONObject ch) {
        if (!store.hasCreds()) {
            showLoginDialog(() -> toggleStar(ch));
            return;
        }
        bg.execute(() -> {
            try {
                JSONObject body = new JSONObject();
                body.put("channel", ch.optString("id"));
                JSONObject r = new JSONObject(api.call("POST", "api/favorites/toggle", null, body.toString()));
                ch.put("fav", r.optBoolean("favorite"));
                main.post(adapter::notifyDataSetChanged);
            } catch (Api.ApiException e) {
                if (e.code == 401) {
                    // Сессия протухла/отсутствует — тихий повторный вход по
                    // сохранённым учётным данным (или диалог, если их нет).
                    ensureLoggedIn(() -> toggleStar(ch));
                } else {
                    main.post(() -> setStatus(e.getMessage(), true));
                }
            } catch (Exception e) {
                main.post(() -> setStatus("Ошибка обновления избранного", true));
            }
        });
    }

    private void openProgramme(JSONObject ch) {
        if (ch == null) return;
        android.content.Intent intent = new android.content.Intent(this, ProgrammeActivity.class);
        intent.putExtra("channel_id", ch.optString("id"));
        intent.putExtra("channel_name", ch.optString("name"));
        startActivity(intent);
    }

    // ------------------------------------------------------------------
    // Вход / настройки / меню
    // ------------------------------------------------------------------

    private void showLoginDialog(Runnable onSuccess) {
        if (isFinishing()) return;
        View view = getLayoutInflater().inflate(R.layout.dialog_login, null);
        EditText loginEdit = view.findViewById(R.id.login);
        EditText passEdit = view.findViewById(R.id.password);
        TextView msg = view.findViewById(R.id.msg);
        loginEdit.setText(store.login());
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Вход")
                .setView(view)
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Войти", null)
                .show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String l = loginEdit.getText().toString().trim();
            String p = passEdit.getText().toString();
            if (l.isEmpty() || p.isEmpty()) {
                msg.setText("Введите логин и пароль");
                msg.setVisibility(View.VISIBLE);
                return;
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
            msg.setVisibility(View.GONE);
            bg.execute(() -> {
                try {
                    String user = api.login(l, p);
                    main.post(() -> {
                        dialog.dismiss();
                        Toast.makeText(this, "Вход выполнен: " + user, Toast.LENGTH_SHORT).show();
                        if (onSuccess != null) onSuccess.run();
                    });
                } catch (Api.ApiException e) {
                    main.post(() -> {
                        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                        msg.setText(e.getMessage());
                        msg.setVisibility(View.VISIBLE);
                    });
                }
            });
        });
    }

    /** «Логотип» как в веб-интерфейсе: EPG обычным цветом, Web — акцентным. */
    private void applyLogoTitle() {
        android.app.ActionBar ab = getActionBar();
        if (ab == null) return;
        ab.setDisplayShowTitleEnabled(false);
        ab.setDisplayShowCustomEnabled(true);
        SpannableString s = new SpannableString("EPGWeb");
        s.setSpan(new StyleSpan(Typeface.BOLD), 0, s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        s.setSpan(new ForegroundColorSpan(getColor(R.color.text)), 0, 3, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        s.setSpan(new ForegroundColorSpan(getColor(R.color.accent)), 3, s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(20);
        ab.setCustomView(t);
    }

    private void showSettingsDialog(boolean firstRun) {
        View view = getLayoutInflater().inflate(R.layout.dialog_settings, null);
        EditText urlEdit = view.findViewById(R.id.url);
        EditText loginEdit = view.findViewById(R.id.login);
        EditText passEdit = view.findViewById(R.id.password);
        Spinner schemeSpin = view.findViewById(R.id.scheme);
        schemeSpin.setAdapter(new ArrayAdapter<>(this, R.layout.row_scheme,
                new String[]{"http://", "https://"}));
        schemeSpin.setSelection(store.server().startsWith("https://") ? 1 : 0);
        urlEdit.setText(store.server());
        loginEdit.setText(store.login());
        passEdit.setText(store.password());
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Настройки сервера")
                .setView(view)
                .setNegativeButton("Отмена", null)
                .setPositiveButton("Сохранить", null)
                .show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String url = urlEdit.getText().toString().trim();
            if (url.isEmpty()) {
                Toast.makeText(this, "Укажите адрес сервера", Toast.LENGTH_SHORT).show();
                return;
            }
            // Схема берётся из выпадающего списка; если пользователь
            // вставил полный адрес — отбрасываем его схему.
            url = url.replaceFirst("(?i)^https?://", "");
            store.server((String) schemeSpin.getSelectedItem() + url);
            String l = loginEdit.getText().toString().trim();
            String p = passEdit.getText().toString();
            if (!l.isEmpty() && !p.isEmpty()) store.creds(l, p);
            else store.forgetCreds();
            dialog.dismiss();
            favOnly = false;
            category = null;
            updateFavBtn();
            updateCatChip();
            loadChannels();
        });
        if (firstRun) {
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setText("Пропустить");
        }
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.main_menu, menu);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.menu_settings) {
            showSettingsDialog(false);
        } else if (id == R.id.menu_refresh) {
            refreshEpg();
        } else if (id == R.id.menu_logout) {
            logout();
        } else {
            return super.onOptionsItemSelected(item);
        }
        return true;
    }

    private void refreshEpg() {
        if (store.server().isEmpty()) { showSettingsDialog(true); return; }
        setStatus("Запрашиваю обновление…", false);
        bg.execute(() -> {
            try {
                JSONObject r = new JSONObject(api.call("POST", "api/refresh", null, null));
                String message = r.optString("message", "обновление запущено");
                main.post(() -> {
                    Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
                    setStatus("Обновление запущено", false);
                });
            } catch (Api.ApiException e) {
                main.post(() -> setStatus(e.getMessage(), true));
            } catch (Exception e) {
                main.post(() -> setStatus("Некорректный ответ сервера", true));
            }
        });
    }

    private void logout() {
        if (!store.hasCreds()) {
            Toast.makeText(this, "Вы не авторизованы", Toast.LENGTH_SHORT).show();
            return;
        }
        bg.execute(() -> {
            try { api.call("POST", "api/logout", null, null); } catch (Exception ignored) { }
            store.clearSession();
            store.forgetCreds();
            main.post(() -> {
                Toast.makeText(this, "Вы вышли из аккаунта", Toast.LENGTH_SHORT).show();
                favOnly = false;
                updateFavBtn();
                loadChannels();
            });
        });
    }

    // ------------------------------------------------------------------
    // Адаптер списка каналов
    // ------------------------------------------------------------------

    private final class ChannelAdapter extends BaseAdapter {
        private final List<JSONObject> items = new ArrayList<>();

        void setItems(List<JSONObject> list) {
            items.clear();
            items.addAll(list);
            notifyDataSetChanged();
        }

        @Override
        public JSONObject getItem(int position) {
            return position >= 0 && position < items.size() ? items.get(position) : null;
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override public int getCount() { return items.size(); }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View row = convertView;
            if (row == null) {
                row = getLayoutInflater().inflate(R.layout.row_channel, parent, false);
            }
            final JSONObject ch = items.get(position);
            TextView name = row.findViewById(R.id.name);
            TextView star = row.findViewById(R.id.star);
            name.setText(ch.optString("name"));
            boolean fav = ch.optBoolean("fav", false);
            star.setText(fav ? "★" : "☆");
            star.setTextColor(fav ? getColor(R.color.gold) : getColor(R.color.muted));
            star.setOnClickListener(v -> toggleStar(ch));
            return row;
        }
    }
}