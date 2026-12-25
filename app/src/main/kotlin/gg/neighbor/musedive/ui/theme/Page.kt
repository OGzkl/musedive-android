// Copyright 2026 notef
// SPDX-License-Identifier: Apache-2.0

package gg.neighbor.musedive.ui.theme

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import gg.neighbor.musedive.R

/** The top of a page under home: a Back key, an optional key on the right, and the page title. */
@Composable
fun PageTop(title: String, onBack: (() -> Unit)?, trailing: @Composable (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(top = Space.s), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) Key("‹ " + stringResource(R.string.back), onBack)
        Spacer(Modifier.weight(1f))
        trailing?.invoke()
    }
    Text(
        title,
        style = MuseType.title,
        modifier = Modifier.padding(top = Space.l, bottom = Space.s).semantics { heading() },
    )
}

/** A scrolling page on the body colour, with responsive margins and a bounded reading width. */
@Composable
fun PageColumn(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            Modifier.widthIn(max = LocalLayout.current.pageWidth).fillMaxWidth().padding(horizontal = Space.side).padding(bottom = Space.xxl),
            content = content,
        )
    }
}
