package com.pdftech.pdf_tech.ui.common

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.pdftech.pdf_tech.R

/** Une recherche dans une liste de l'écran, à mesure de la frappe. */
@Composable
fun SearchField(@StringRes label: Int, searched: String, onSearch: (String) -> Unit) = OutlinedTextField(
    value = searched,
    onValueChange = onSearch,
    modifier = Modifier.fillMaxWidth(),
    label = { Text(stringResource(label)) },
    leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
    trailingIcon = {
        if (searched.isNotEmpty()) {
            IconButton(onClick = { onSearch("") }) {
                Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.search_clear))
            }
        }
    },
    singleLine = true,
)
