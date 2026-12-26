package com.andrerinas.openheadunit.bike

import com.andrerinas.openheadunit.aap.protocol.proto.NavigationStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The rest of the route as Android Auto last sent it, for the yellow sign on the Home dashboard. */
object BikeRoute {
    data class Left(val place: String, val arrival: String, val seconds: Long?, val meters: Int?)

    private val state = MutableStateFlow<Left?>(null)
    val left = state.asStateFlow()

    fun update(position: NavigationStatus.NavigationCurrentPosition, places: NavigationStatus.NavigationState?) {
        val next = position.destinationDistancesList.firstOrNull() ?: return
        state.value = Left(
            place = places?.destinationsList?.firstOrNull()?.address.orEmpty().substringBefore(',').trim(),
            arrival = if (next.hasEstimatedTimeAtArrival()) next.estimatedTimeAtArrival.trim() else "",
            seconds = if (next.hasTimeToArrivalSeconds()) next.timeToArrivalSeconds else null,
            meters = if (next.hasDistance() && next.distance.hasMeters()) next.distance.meters else null
        )
    }

    fun clear() {
        state.value = null
    }
}
