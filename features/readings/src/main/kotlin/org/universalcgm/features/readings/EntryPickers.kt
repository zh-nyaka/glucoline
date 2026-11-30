package org.universalcgm.features.readings
import androidx.compose.runtime.Composable

/** Profile display name in the current app language (ru → name, en → nameEn). */
@Composable
internal fun profileDisplayName(profile: org.universalcgm.core.model.InsulinProfile): String {
    val context = androidx.compose.ui.platform.LocalContext.current
    return if (org.universalcgm.core.database.currentLanguage(context) == "en") profile.nameEn else profile.name
}

/** Carb kind label in the current app language. */
@Composable
internal fun kindDisplayLabel(kind: org.universalcgm.core.model.CarbKind): String {
    val context = androidx.compose.ui.platform.LocalContext.current
    return if (org.universalcgm.core.database.currentLanguage(context) == "en") kind.labelEn else kind.label
}
