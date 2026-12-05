package tw.luitl.noveltranslator.ui

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/** A string resource and its format arguments, resolved only where Compose has a Context. */
internal data class UiText(@StringRes val id: Int, val args: List<Any> = emptyList()) {
    constructor(@StringRes id: Int, vararg args: Any) : this(id, args.toList())
}

@Composable
internal fun UiText.resolve(): String = stringResource(id, *args.toTypedArray())
