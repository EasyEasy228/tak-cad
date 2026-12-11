package com.takdispatch.atak.i18n

import android.content.Context

object StringsL10n {
    private const val PREFS = "tak_cad_prefs"
    private const val KEY_LANG = "lang"

    @Volatile
    var isRussian: Boolean = true
        private set

    fun init(ctx: Context) {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        isRussian = prefs.getString(KEY_LANG, "RU") != "EN"
    }

    fun toggle(ctx: Context): Boolean {
        isRussian = !isRussian
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LANG, if (isRussian) "RU" else "EN")
            .apply()
        return isRussian
    }

    fun t(ru: String, en: String): String = if (isRussian) ru else en
}
