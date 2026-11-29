package com.potatomeet.app.data.remote.dto

import kotlinx.serialization.Serializable

@Serializable
data class PotatoDrawAssignmentDto(val memberId: String, val label: String)

@Serializable
data class PotatoDrawDto(val id: String, val assignments: List<PotatoDrawAssignmentDto>)

@Serializable
data class PotatoDrawResponse(val draw: PotatoDrawDto? = null)

@Serializable
data class PotatoDrawRequest(
    val memberIds: List<String>,
    val labels: List<String>,
    val expectedDrawId: String? = null,
)
