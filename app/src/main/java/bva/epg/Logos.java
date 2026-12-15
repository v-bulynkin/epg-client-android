package bva.epg;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.View;
import android.widget.ImageView;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Загрузка логотипов каналов: LRU-кэш в памяти + один фоновый поток.
 *
 * Картинки тянутся через прокси сервера (api/logo?url=...): тот же origin,
 * что и API, — работает и с http-, и с https-сервером, и при AUTH_REQUIRED=1
 * (метод fetchBytes отправляет cookie сессии).
 */
final class Logos {

    private static final LruCache<String, Bitmap> CACHE = new LruCache<>(128);
    private static final ExecutorService BG = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private Logos() { }

    /**
     * Асинхронно загружает логотип в ImageView. Ключ кэша — исходный URL
     * иконки из JSON канала. Тег view хранит ожидаемый URL: если строка
     * списка была переиспользована под другой канал, картинка не покажется.
     */
    static void load(ImageView iv, Api api, String iconUrl) {
        Bitmap cached = CACHE.get(iconUrl);
        if (cached != null) {
            iv.setTag(iconUrl);
            iv.setImageBitmap(cached);
            iv.setVisibility(View.VISIBLE);
            return;
        }
        iv.setTag(null);
        iv.setVisibility(View.GONE);
        BG.execute(() -> {
            Map<String, String> params = new LinkedHashMap<>();
            params.put("url", iconUrl);
            byte[] data = api.fetchBytes("api/logo", params);
            final Bitmap bmp = (data != null && data.length > 0)
                    ? BitmapFactory.decodeByteArray(data, 0, data.length) : null;
            if (bmp == null) return;
            CACHE.put(iconUrl, bmp);
            MAIN.post(() -> {
                if (iconUrl.equals(iv.getTag())) {
                    iv.setImageBitmap(bmp);
                    iv.setVisibility(View.VISIBLE);
                }
            });
        });
    }
}