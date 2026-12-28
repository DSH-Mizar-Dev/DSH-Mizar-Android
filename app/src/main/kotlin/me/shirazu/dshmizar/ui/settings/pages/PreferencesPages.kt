package me.shirazu.dshmizar.ui.settings.pages

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import me.shirazu.dshmizar.R
import me.shirazu.dshmizar.domain.AccentTint
import me.shirazu.dshmizar.domain.AppPreferences
import me.shirazu.dshmizar.domain.ReadingScale
import me.shirazu.dshmizar.ui.settings.SettingSegmented
import me.shirazu.dshmizar.ui.settings.SettingToggle
import me.shirazu.dshmizar.ui.settings.SettingsNote
import me.shirazu.dshmizar.ui.settings.SettingsPageHeader

/**
 * Reading and appearance preferences, drawn with the same native rows as the rest of
 * the settings shelves. Values and callbacks arrive as props so the page is pure.
 */
@Composable
internal fun ReadingSettingsPage(
    preferences: AppPreferences,
    onReadingScale: ((ReadingScale) -> Unit)?,
    onWrapCodeBlocks: ((Boolean) -> Unit)?,
    onTypewriterStreaming: ((Boolean) -> Unit)?,
    onExpandThinkingByDefault: ((Boolean) -> Unit)?,
    onAccentTint: ((AccentTint) -> Unit)?,
    onBack: () -> Unit,
    onDone: () -> Unit,
) {
    Column {
        SettingsPageHeader(stringResource(R.string.prefs_topic_reading), onBack, onDone)

        val scales = ReadingScale.entries
        SettingSegmented(
            label = stringResource(R.string.prefs_reading_scale),
            options = scales.map { stringResource(readingScaleLabel(it)) },
            selected = scales.indexOf(preferences.readingScale).coerceAtLeast(0),
            onSelect = { index -> onReadingScale?.invoke(scales[index]) },
            modifier = Modifier.testTag("settings.reading.scale"),
        )

        SettingToggle(
            label = stringResource(R.string.prefs_wrap_code_blocks),
            checked = preferences.wrapCodeBlocks,
            onChange = { onWrapCodeBlocks?.invoke(it) },
            modifier = Modifier.testTag("settings.reading.wrapCodeBlocks"),
        )

        SettingToggle(
            label = stringResource(R.string.prefs_typewriter_streaming),
            checked = preferences.typewriterStreaming,
            onChange = { onTypewriterStreaming?.invoke(it) },
            modifier = Modifier.testTag("settings.reading.typewriterStreaming"),
        )
        SettingsNote(stringResource(R.string.prefs_typewriter_streaming_note))

        SettingToggle(
            label = stringResource(R.string.prefs_expand_thinking),
            checked = preferences.expandThinkingByDefault,
            onChange = { onExpandThinkingByDefault?.invoke(it) },
            modifier = Modifier.testTag("settings.reading.expandThinking"),
        )

        val tints = AccentTint.entries
        SettingSegmented(
            label = stringResource(R.string.prefs_accent_tint),
            options = tints.map { stringResource(accentLabel(it)) },
            selected = tints.indexOf(preferences.accentTint).coerceAtLeast(0),
            onSelect = { index -> onAccentTint?.invoke(tints[index]) },
            modifier = Modifier.testTag("settings.reading.accentTint"),
        )
        SettingsNote(stringResource(R.string.prefs_accent_note))
        SettingsNote(stringResource(R.string.prefs_reading_note))
    }
}

/**
 * Composer and interaction preferences. Every switch is local to this phone and is
 * stored for the conversation screen to read.
 */
@Composable
internal fun ComposerSettingsPage(
    preferences: AppPreferences,
    onHoldToDictateEnabled: ((Boolean) -> Unit)?,
    onDictationAutoSend: ((Boolean) -> Unit)?,
    onScrollDismissesKeyboard: ((Boolean) -> Unit)?,
    onAutoFocusComposerOnOpen: ((Boolean) -> Unit)?,
    onSwipeToOpenDrawers: ((Boolean) -> Unit)?,
    onBack: () -> Unit,
    onDone: () -> Unit,
) {
    Column {
        SettingsPageHeader(stringResource(R.string.prefs_topic_composer), onBack, onDone)
        SettingToggle(
            label = stringResource(R.string.prefs_hold_to_dictate),
            checked = preferences.holdToDictateEnabled,
            onChange = { onHoldToDictateEnabled?.invoke(it) },
            modifier = Modifier.testTag("settings.composer.holdToDictate"),
        )
        SettingToggle(
            label = stringResource(R.string.prefs_dictation_auto_send),
            checked = preferences.dictationAutoSend,
            onChange = { onDictationAutoSend?.invoke(it) },
            modifier = Modifier.testTag("settings.composer.dictationAutoSend"),
        )
        SettingToggle(
            label = stringResource(R.string.prefs_scroll_dismiss_keyboard),
            checked = preferences.scrollDismissesKeyboard,
            onChange = { onScrollDismissesKeyboard?.invoke(it) },
            modifier = Modifier.testTag("settings.composer.scrollDismissesKeyboard"),
        )
        SettingToggle(
            label = stringResource(R.string.prefs_auto_focus_composer),
            checked = preferences.autoFocusComposerOnOpen,
            onChange = { onAutoFocusComposerOnOpen?.invoke(it) },
            modifier = Modifier.testTag("settings.composer.autoFocusComposerOnOpen"),
        )
        SettingToggle(
            label = stringResource(R.string.prefs_swipe_open_drawers),
            checked = preferences.swipeToOpenDrawers,
            onChange = { onSwipeToOpenDrawers?.invoke(it) },
            modifier = Modifier.testTag("settings.composer.swipeToOpenDrawers"),
        )
        SettingsNote(stringResource(R.string.prefs_composer_note))
    }
}

private fun readingScaleLabel(scale: ReadingScale): Int = when (scale) {
    ReadingScale.STANDARD -> R.string.prefs_reading_scale_standard
    ReadingScale.LARGE -> R.string.prefs_reading_scale_large
    ReadingScale.EXTRA_LARGE -> R.string.prefs_reading_scale_extra_large
}

private fun accentLabel(tint: AccentTint): Int = when (tint) {
    AccentTint.DEFAULT -> R.string.prefs_accent_mizar
    AccentTint.INDIGO -> R.string.prefs_accent_indigo
    AccentTint.EMERALD -> R.string.prefs_accent_emerald
    AccentTint.CORAL -> R.string.prefs_accent_coral
    AccentTint.GRAPHITE -> R.string.prefs_accent_graphite
}
