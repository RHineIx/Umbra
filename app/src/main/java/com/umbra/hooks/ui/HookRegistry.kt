package com.umbra.hooks.ui

import com.umbra.hooks.R

data class HookItem(
    val titleResId: Int,
    val descriptionResId: Int,
    val packageName: String,
)

object HookRegistry {
    fun getOtherHooks(): List<HookItem> {
        return listOf(
            HookItem(
                titleResId = R.string.title_pydroid,
                descriptionResId = R.string.desc_pydroid_features,
                packageName = ScopePackages.PYDROID
            ),
            HookItem(
                titleResId = R.string.title_grafika,
                descriptionResId = R.string.desc_grafika_features,
                packageName = ScopePackages.GRAFIKA
            ),
            HookItem(
                titleResId = R.string.title_showly,
                descriptionResId = R.string.desc_showly_features,
                packageName = ScopePackages.SHOWLY
            )
        )
    }
}
