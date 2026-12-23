package app.plasmatv.tv.ui.profile

import android.content.Context
import android.content.res.Configuration
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import app.plasmatv.design.LocalUiLanguage
import java.util.Locale

/** Text of the screen in the profile language; a test supplies its own (resources of either language read from the XML). */
internal interface UiText {
    operator fun invoke(@StringRes id: Int, vararg args: Any): String
    fun plural(@PluralsRes id: Int, quantity: Int, vararg args: Any): String
}

internal class ProfileText(private val context: Context) : UiText {
    override operator fun invoke(@StringRes id: Int, vararg args: Any): String =
        if (args.isEmpty()) context.getString(id) else context.getString(id, *args)

    /** Quantity string whose only argument is [count]. */
    fun count(@PluralsRes id: Int, count: Int): String = context.resources.getQuantityString(id, count, count)

    /** Quantity string with its own [args] (the first one is usually the count itself). */
    override fun plural(@PluralsRes id: Int, quantity: Int, vararg args: Any): String =
        context.resources.getQuantityString(id, quantity, *args)
}

@Composable
internal fun rememberProfileText(language: String = LocalUiLanguage.current): ProfileText {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    return remember(context, configuration, language) { profileText(context, language, configuration) }
}

internal fun profileText(context: Context, language: String, configuration: Configuration = context.resources.configuration): ProfileText {
    val translated = Configuration(configuration).apply { setLocale(Locale.forLanguageTag(language)) }
    return ProfileText(context.createConfigurationContext(translated))
}

@Composable
internal fun ProfileLanguage(language: String, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalUiLanguage provides language, content = content)
}
