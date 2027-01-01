package bva.epg;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Программа одного канала на выбранный день.
 *
 * Для сегодняшнего дня текущая программа поднимается наверх и
 * подсвечивается; для других дней — обычный порядок. Сегодняшняя
 * дата в ленте чипов помечена зелёной точкой.
 */
public class ProgrammeActivity extends Activity {

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService bg = Executors.newSingleThreadExecutor();

    private Store store;
    private Api api;
    private String channelId = "";
    private String channelName = "";

    private LinearLayout datesBar;
    private android.widget.HorizontalScrollView datesScroll;
    private TextView statusText, emptyText;
    private ListView list;
    private ProgAdapter adapter;

    private final List<LocalDate> dates = new ArrayList<>();
    private LocalDate selectedDate;
    private String currentProgId = null; // id текущей программы (только для сегодня)
    private int currentProgPos = -1;     // её позиция в списке (-1 если нет)
    private boolean retryPending = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_programmes);

        store = new Store(this);
        api = new Api(store);
        channelId = getIntent().getStringExtra("channel_id");
        channelName = getIntent().getStringExtra("channel_name");
        if (channelName == null) channelName = "";
        setTitle(channelName.isEmpty() ? "Программа" : channelName);
        if (getActionBar() != null) getActionBar().setDisplayHomeAsUpEnabled(true);

        datesBar = findViewById(R.id.dates);
        datesScroll = findViewById(R.id.datesScroll);
        statusText = findViewById(R.id.status);
        emptyText = findViewById(R.id.empty);
        list = findViewById(R.id.list);

        adapter = new ProgAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, v, position, id) -> showDetails(adapter.getItem(position)));

        loadDatesAndProgrammes();
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        bg.shutdownNow();
        super.onDestroy();
    }

    @Override
    public boolean onOptionsItemSelected(android.view.MenuItem item) {
        if (item != null && item.getItemId() == android.R.id.home) {
            finish();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    // ------------------------------------------------------------------
    // Данные
    // ------------------------------------------------------------------

    private int tzMinutes() {
        int off = TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60000;
        return Math.max(-840, Math.min(840, off));
    }

    private void loadDatesAndProgrammes() {
        if (store.server().isEmpty()) {
            setStatus("Сервер не задан", true);
            return;
        }
        setStatus("Загрузка…", false);
        bg.execute(() -> {
            try {
                JSONObject st = new JSONObject(api.call("GET", "api/status", null, null));
                String state = st.optString("state", "");
                if ("error".equals(state)) {
                    String err = st.optString("error", "");
                    main.post(() -> setStatus("Источник: " + (err.isEmpty() ? "ошибка" : err), true));
                    return;
                }
                Map<String, String> params = new LinkedHashMap<>();
                params.put("tz", String.valueOf(tzMinutes()));
                buildDates(api.call("GET", "api/dates", params, null));
                main.post(this::renderDateChips);
                loadProgrammes();
            } catch (Api.ApiException e) {
                handleError(e);
            } catch (Exception e) {
                handleError(new Api.ApiException(0, "Некорректный ответ сервера"));
            }
        });
    }

    /** Список дат приходит с сервера (GET /api/dates?tz=...): сервер знает
     *  настройки окна (-EPG_PAST_DAYS/+EPG_FUTURE_DAYS) и реальные границы
     *  данных в базе, поэтому приложение не дублирует эту логику и просто
     *  отображает готовый список ISO-дат. */
    private void buildDates(String body) throws Exception {
        dates.clear();
        JSONArray arr = new JSONObject(body).optJSONArray("dates");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                dates.add(LocalDate.parse(arr.getString(i)));
            }
        }
        LocalDate today = LocalDate.now();
        selectedDate = dates.contains(today) ? today : (dates.isEmpty() ? today : dates.get(0));
    }

    private void loadProgrammes() {
        if (selectedDate == null) return;
        setStatus("Загрузка…", false);
        Map<String, String> params = new LinkedHashMap<>();
        params.put("channel", channelId);
        params.put("date", selectedDate.toString());
        params.put("tz", String.valueOf(tzMinutes()));
        bg.execute(() -> {
            try {
                JSONObject r = new JSONObject(api.call("GET", "api/programmes", params, null));
                JSONArray items = r.getJSONArray("items");
                List<JSONObject> prog = new ArrayList<>();
                for (int i = 0; i < items.length(); i++) prog.add(items.getJSONObject(i));
                currentProgId = null;
                currentProgPos = -1;
                if (selectedDate.equals(LocalDate.now())) {
                    // сегодняшняя текущая программа подсвечивается, а список
                    // остаётся в хронологическом порядке: прокрутка сразу
                    // идёт к ней (как в веб-интерфейсе), более ранние
                    // передачи доступны прокруткой вверх.
                    long now = System.currentTimeMillis() / 1000;
                    for (int i = 0; i < prog.size(); i++) {
                        JSONObject p = prog.get(i);
                        if (p.optLong("start") <= now && now < p.optLong("stop")) {
                            currentProgId = p.optString("id");
                            currentProgPos = i;
                            break;
                        }
                    }
                }
                final int scrollPos = currentProgPos;
                main.post(() -> {
                    adapter.setItems(prog);
                    emptyText.setVisibility(prog.isEmpty() ? View.VISIBLE : View.GONE);
                    if (prog.isEmpty()) emptyText.setText("На эту дату нет данных");
                    if (scrollPos >= 0) {
                        // сегодняшний день: текущая программа — самой верхней видимой строкой
                        list.post(() -> list.setSelectionFromTop(scrollPos, 0));
                    } else {
                        // остальные дни: всегда с начала списка
                        list.post(() -> list.setSelection(0));
                    }
                    setStatus("", false);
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
                bg.execute(() -> {
                    try {
                        api.login(store.login(), store.password());
                        main.post(this::loadProgrammes);
                    } catch (Api.ApiException ex) {
                        store.forgetCreds();
                        main.post(() -> {
                            setStatus("Нужен вход — вернитесь и войдите в главном экране", true);
                            showLoginDialog();
                        });
                    }
                });
            } else {
                setStatus("Нужен вход", true);
                showLoginDialog();
            }
            return;
        }
        if (e.code == 503) {
            setStatus("Программа ещё загружается…", false);
            if (!retryPending) {
                retryPending = true;
                main.postDelayed(() -> {
                    retryPending = false;
                    if (!isFinishing() && !isDestroyed()) loadDatesAndProgrammes();
                }, 5000);
            }
            return;
        }
        setStatus(e.getMessage() == null ? "Ошибка" : e.getMessage(), true);
    }

    private void setStatus(String text, boolean error) {
        statusText.setText(text);
        statusText.setTextColor(error ? getColor(R.color.err) : getColor(R.color.muted));
    }

    // ------------------------------------------------------------------
    // Чипы дат
    // ------------------------------------------------------------------

    private final SimpleDateFormat dayFmt =
            new SimpleDateFormat("EEE dd.MM", new Locale("ru"));

    private void renderDateChips() {
        datesBar.removeAllViews();
        final LocalDate today = LocalDate.now();
        final TextView[] sel = new TextView[1]; // выбранный чип — для центрирования
        for (LocalDate d : dates) {
            TextView chip = new TextView(this);
            boolean isToday = d.equals(today);
            boolean isSelected = d.equals(selectedDate);
            String label = dayFmt.format(Date.from(d.atStartOfDay(ZoneId.systemDefault()).toInstant()));
            if (isToday) {
                Spannable s = new SpannableString("● " + label);
                s.setSpan(new ForegroundColorSpan(getColor(R.color.ok)), 0, 2,
                        Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                s.setSpan(new StyleSpan(Typeface.BOLD), 0, s.length(),
                        Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                chip.setText(s);
            } else {
                chip.setText(label);
            }
            chip.setTextSize(13);
            int pad = dp(12);
            chip.setPadding(pad, dp(6), pad, dp(6));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(6);
            chip.setLayoutParams(lp);
            chip.setBackgroundResource(isSelected ? R.drawable.chip_active : R.drawable.chip);
            chip.setTextColor(isSelected ? 0xFFFFFFFF : getColor(R.color.text));
            chip.setOnClickListener(v -> {
                selectedDate = d;
                renderDateChips();
                loadProgrammes();
            });
            datesBar.addView(chip);
            if (isSelected) sel[0] = chip;
        }
        // В центре экрана — выбранный день (а не сегодняшний).
        if (sel[0] != null) {
            final TextView selChip = sel[0];
            selChip.post(() -> {
                int x = selChip.getLeft() - (datesScroll.getWidth() - selChip.getWidth()) / 2;
                datesScroll.scrollTo(Math.max(0, x), 0);
            });
        }
    }

    private int dp(int v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }

    // ------------------------------------------------------------------
    // Полное описание программы
    // ------------------------------------------------------------------

    private void showDetails(JSONObject p) {
        if (p == null) return;
        String title = p.optString("title");
        StringBuilder sb = new StringBuilder();
        sb.append(timeRange(p)).append("\n");
        String rating = p.optString("rating");
        if (rating != null && !rating.isEmpty() && !"0".equals(rating)) {
            sb.append("Рейтинг: ").append(rating).append("\n");
        }
        String cats = p.optString("categories");
        if (cats != null && !cats.isEmpty()) {
            sb.append("Категории: ").append(cats).append("\n");
        }
        String desc = p.optString("desc");
        if (desc != null && !desc.isEmpty()) {
            sb.append("\n").append(desc);
        }
        new AlertDialog.Builder(this)
                .setTitle(title.isEmpty() ? "Программа" : title)
                .setMessage(sb.toString().trim())
                .setPositiveButton("Закрыть", null)
                .show();
    }

    private String timeRange(JSONObject p) {
        SimpleDateFormat hm = new SimpleDateFormat("HH:mm", Locale.getDefault());
        long start = p.optLong("start");
        long stop = p.optLong("stop");
        String s = hm.format(new Date(start * 1000));
        String e2 = hm.format(new Date(stop * 1000));
        long mins = Math.max(0, (stop - start) / 60);
        String dur;
        if (mins >= 60) {
            long h = mins / 60, m = mins % 60;
            dur = m == 0 ? h + " ч" : h + " ч " + m + " мин";
        } else {
            dur = mins + " мин";
        }
        return s + "–" + e2 + "  (" + dur + ")";
    }

    // ------------------------------------------------------------------
    // Вход (как в главном экране, компактно)
    // ------------------------------------------------------------------

    private void showLoginDialog() {
        if (isFinishing()) return;
        View view = getLayoutInflater().inflate(R.layout.dialog_login, null);
        android.widget.EditText loginEdit = view.findViewById(R.id.login);
        android.widget.EditText passEdit = view.findViewById(R.id.password);
        TextView msg = view.findViewById(R.id.msg);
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
            bg.execute(() -> {
                try {
                    api.login(l, p);
                    main.post(() -> {
                        dialog.dismiss();
                        loadDatesAndProgrammes();
                    });
                } catch (Api.ApiException e) {
                    main.post(() -> {
                        msg.setText(e.getMessage());
                        msg.setVisibility(View.VISIBLE);
                    });
                }
            });
        });
    }

    // ------------------------------------------------------------------
    // Адаптер строк программы
    // ------------------------------------------------------------------

    private final class ProgAdapter extends BaseAdapter {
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
                row = getLayoutInflater().inflate(R.layout.row_programme, parent, false);
            }
            JSONObject p = items.get(position);
            TextView time = row.findViewById(R.id.time);
            TextView title = row.findViewById(R.id.title);
            TextView desc = row.findViewById(R.id.desc);

            SimpleDateFormat hm = new SimpleDateFormat("HH:mm", Locale.getDefault());
            time.setText(hm.format(new Date(p.optLong("start") * 1000)));

            String t = p.optString("title");
            title.setText(t.isEmpty() ? "(без названия)" : t);

            String d = p.optString("desc");
            desc.setText(d == null ? "" : d);
            desc.setVisibility(d == null || d.trim().isEmpty() ? View.GONE : View.VISIBLE);

            boolean isCurrent = currentProgId != null && currentProgId.equals(p.optString("id"));
            row.setBackgroundResource(isCurrent ? R.drawable.row_current : android.R.color.transparent);
            title.setTextColor(isCurrent ? getColor(R.color.ok) : getColor(R.color.text));
            return row;
        }
    }
}