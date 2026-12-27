package com.pdftech.pdf_tech.ui.common

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import com.pdftech.pdf_tech.R

/** La saisie de [entry], sous une fenêtre protégée ; [onDone] quand le clavier la dit finie. */
@Composable
internal fun PasswordFields(entry: PasswordEntry, onDone: () -> Unit) {
    SecureWindow()
    val both = entry.need == PasswordNeed.BOTH
    val second = remember { FocusRequester() }
    PasswordField(
        label = if (entry.need == PasswordNeed.OPENING) R.string.password_label else R.string.password_owner_label,
        value = entry.opening,
        onChange = { entry.opening = it },
        // « Suivant » vise le second champ : par défaut, il irait à l'œil du premier (vu sur le S9, Read Files Tech).
        imeAction = if (both) ImeAction.Next else ImeAction.Done,
        onImeAction = { if (both) second.requestFocus() else onDone() },
    )
    if (both) {
        PasswordField(
            label = R.string.password_user_label,
            value = entry.user,
            onChange = { entry.user = it },
            imeAction = ImeAction.Done,
            onImeAction = onDone,
            modifier = Modifier.focusRequester(second),
        )
    }
}

/**
 * Un mot de passe masqué, que l'œil montre, sans suggestion ni correction. Repris de Read Files Tech
 * (`ui/vault/VaultFields.kt`, commit 3f474a8, D-016). Pas le champ protégé de Compose : il se déclare mot de passe au
 * service de remplissage automatique, qui proposerait de garder celui du document.
 */
@Composable
private fun PasswordField(
    @StringRes label: Int,
    value: String,
    onChange: (String) -> Unit,
    imeAction: ImeAction,
    onImeAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var visible by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text(stringResource(label)) },
        trailingIcon = {
            IconButton(onClick = { visible = !visible }) {
                Icon(
                    if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                    contentDescription = stringResource(if (visible) R.string.password_hide else R.string.password_show),
                )
            }
        },
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = imeAction),
        keyboardActions = KeyboardActions(onAny = { onImeAction() }),
    )
}
