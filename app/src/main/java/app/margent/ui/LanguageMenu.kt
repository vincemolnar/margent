package app.margent.ui

import android.icu.util.ULocale
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import app.margent.core.lang.Languages

/**
 * The language dropdown (SPEC.md → Language): the major languages by English name, each with
 * its flag and its own name. With [autoLabel], a first entry "Auto" picks null (guess).
 */
@Composable
fun LanguageMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    current: String?,
    onPick: (String?) -> Unit,
    autoLabel: String? = null,
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        val selected = current?.let(Languages::normalize)
        if (autoLabel != null) {
            DropdownMenuItem(
                text = { Text(autoLabel) },
                trailingIcon = { if (current == null) Icon(AppIcons.Check, contentDescription = "Selected") },
                onClick = { onPick(null) },
            )
        }
        // Names and flags come from ICU: computed once per opening, not on every recomposition.
        val entries = remember(current) { Languages.choices(current).map { Entry(it, flag(it), Languages.englishName(it), Languages.nativeName(it)) } }
        for ((tag, flagText, english, native) in entries) {
            DropdownMenuItem(
                leadingIcon = { Text(flagText, style = MaterialTheme.typography.titleMedium) },
                text = {
                    Column {
                        Text(english)
                        Text(native, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                trailingIcon = { if (tag.equals(selected, ignoreCase = true)) Icon(AppIcons.Check, contentDescription = "Selected") },
                onClick = { onPick(tag) },
            )
        }
    }
}

private data class Entry(val tag: String, val flag: String, val english: String, val native: String)

/**
 * The flag of a language tag: its region ("de-AT" → 🇦🇹), else the language's most likely
 * region ("de" → 🇩🇪, "en" → 🇺🇸); the language code if there is none.
 */
fun flag(language: String): String {
    val locale = ULocale.forLanguageTag(language.replace('_', '-'))
    val region = locale.country.ifEmpty { ULocale.addLikelySubtags(locale).country }
    if (region.length != 2 || !region.all { it in 'A'..'Z' }) return Languages.base(language).uppercase()
    return region.map { String(Character.toChars(0x1F1E6 + (it - 'A'))) }.joinToString("")
}
