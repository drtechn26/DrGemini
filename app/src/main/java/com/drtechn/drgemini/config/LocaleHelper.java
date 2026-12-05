package com.drtechn.drgemini.config;

import android.content.Context;
import android.content.res.Configuration;
import android.os.LocaleList;

import androidx.annotation.NonNull;

import java.util.Locale;

public final class LocaleHelper {

    public static final String LANG_EN = "en";
    public static final String LANG_ID = "id";

    private LocaleHelper() {
    }

    @NonNull
    public static Context wrap(@NonNull Context base) {
        String lang = new PrefManager(base).getAppLanguage();
        return wrapWithLanguage(base, lang);
    }

    @NonNull
    public static Context wrapWithLanguage(@NonNull Context base, @NonNull String lang) {
        LocaleList localeList = LANG_ID.equalsIgnoreCase(lang)
                ? new LocaleList(Locale.forLanguageTag("id-ID"), Locale.forLanguageTag("in-ID"))
                : new LocaleList(Locale.ENGLISH);
        Configuration config = new Configuration(base.getResources().getConfiguration());
        config.setLocales(localeList);
        return base.createConfigurationContext(config);
    }
}
