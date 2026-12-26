package com.sukisu.nova.ui.navigation3

import kotlinx.parcelize.Parcelize
import kotlinx.serialization.Serializable

@Parcelize
@Serializable
data class CommandStoreRoute(val source: String? = null) : Route
