package com.pdftech.pdf_tech.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.pdftech.pdf_tech.R
import com.pdftech.pdf_tech.core.TextSearch
import com.pdftech.pdf_tech.ui.common.SearchField
import com.pdftech.pdf_tech.ui.common.ToolCard
import com.pdftech.pdf_tech.ui.common.ToolCatalog
import com.pdftech.pdf_tech.ui.theme.Spacing

/** Le catalogue, et rien d'autre : un outil promis et absent reste impossible. */
@Composable
internal fun ToolsTab(onOpen: (ToolCatalog) -> Unit, modifier: Modifier) {
    var searched by rememberSaveable { mutableStateOf("") }
    val search = TextSearch(searched)
    val found = ToolCatalog.entries.filter {
        search.isIn(stringResource(it.title)) || search.isIn(stringResource(it.summary))
    }
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(Spacing.screen),
        verticalArrangement = Arrangement.spacedBy(Spacing.gap),
    ) {
        item { SearchField(R.string.search_tools, searched, onSearch = { searched = it }) }
        if (found.isEmpty()) item { Text(stringResource(R.string.search_nothing)) }
        items(found, key = ToolCatalog::name) { ToolCard(it, onOpen = { onOpen(it) }) }
    }
}
