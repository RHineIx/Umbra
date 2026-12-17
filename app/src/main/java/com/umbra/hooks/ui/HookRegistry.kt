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
                titleResId = R.string.title_grafika,
                descriptionResId = R.string.desc_grafika_features,
                packageName = ScopePackages.GRAFIKA
            )
        )
    }
}
