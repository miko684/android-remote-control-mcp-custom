package com.danielealbano.androidremotecontrolmcp.data.model

import kotlinx.serialization.Serializable

/** A saved peer used by the group-control tool. */
@Serializable
data class GroupPeer(
    val id: String,
    val url: String,
    val token: String,
)
