package io.github.garnajee.dashcamconnector;

import android.content.Context;
import android.os.LocaleList;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

final class Strings {
    static final String SYSTEM = "system";
    static final String FRENCH = "fr-FR";
    static final String ENGLISH = "en-US";
    private static final Map<String, JSONObject> CACHE = new HashMap<>();

    private final Locale locale;
    private final JSONObject dictionary;
    private final JSONObject fallback;

    Strings(Context context, String selection) {
        String language = FRENCH.equals(selection) || ENGLISH.equals(selection) ? selection : systemLanguage(context);
        locale = Locale.forLanguageTag(language);
        fallback = load(context, ENGLISH);
        dictionary = load(context, language);
    }

    private static String systemLanguage(Context context) {
        LocaleList system = context.getResources().getConfiguration().getLocales();
        for (int i = 0; i < system.size(); i++) {
            String language = system.get(i).getLanguage();
            if (language.equals("fr")) return FRENCH;
            if (language.equals("en")) return ENGLISH;
        }
        return ENGLISH;
    }

    private static synchronized JSONObject load(Context context, String language) {
        JSONObject cached = CACHE.get(language);
        if (cached != null) return cached;
        try (InputStream input = context.getAssets().open("locales/" + language + ".json")) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[4096];
            int n;
            while ((n = input.read(chunk)) != -1) buffer.write(chunk, 0, n);
            JSONObject loaded = new JSONObject(new String(buffer.toByteArray(), StandardCharsets.UTF_8));
            CACHE.put(language, loaded);
            return loaded;
        } catch (IOException | JSONException exception) {
            throw new IllegalStateException("Invalid bundled locale " + language, exception);
        }
    }

    String text(String key, Object... args) {
        String value = dictionary.optString(key, fallback.optString(key, key));
        return args.length == 0 ? value : String.format(locale, value, args);
    }
}
