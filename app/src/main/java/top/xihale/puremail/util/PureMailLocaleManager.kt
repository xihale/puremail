package top.xihale.puremail.util

import android.app.LocaleManager
import android.content.Context
import android.os.Build
import android.os.LocaleList

/**
 * Supported per-app language selections matching `res/xml/locales_config.xml`.
 */
enum class AppLanguage(
    val languageTag: String?,
) {
    SYSTEM(null),
    ENGLISH("en"),
    CHINESE("zh"),
}

/**
 * Android 13+ (API 33+) per-app language manager backed directly by [LocaleManager].
 *
 * Works with [androidx.fragment.app.FragmentActivity] without requiring `AppCompatActivity`.
 * On API < 33, queries report [AppLanguage.SYSTEM] and mutations cleanly no-op.
 */
object PureMailLocaleManager {
    fun isSupported(sdkInt: Int = Build.VERSION.SDK_INT): Boolean = sdkInt >= Build.VERSION_CODES.TIRAMISU

    fun getCurrentLanguage(context: Context): AppLanguage {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return AppLanguage.SYSTEM
        val localeManager =
            context.getSystemService(LocaleManager::class.java)
                ?: return AppLanguage.SYSTEM
        val locales = localeManager.applicationLocales
        if (locales.isEmpty) return AppLanguage.SYSTEM
        val primaryLanguage = locales.get(0)?.language
        return resolveAppLanguage(primaryLanguage)
    }

    fun setLanguage(
        context: Context,
        language: AppLanguage,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val localeManager = context.getSystemService(LocaleManager::class.java) ?: return
        localeManager.applicationLocales =
            if (language.languageTag == null) {
                LocaleList.getEmptyLocaleList()
            } else {
                LocaleList.forLanguageTags(language.languageTag)
            }
    }

    internal fun resolveAppLanguage(languageCode: String?): AppLanguage =
        when (languageCode?.lowercase()) {
            "zh" -> AppLanguage.CHINESE
            "en" -> AppLanguage.ENGLISH
            else -> AppLanguage.SYSTEM
        }
}
