package com.idupi.app.ui.iducar

import com.idupi.app.data.vehicle.VideoConsent
import com.idupi.app.data.vehicle.VideoConsentPurpose
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarVideoPolicyTest {

    private fun consent(tripId: String) = VideoConsent(
        id = "c1",
        signedAtMillis = 1_000L,
        tripId = tripId,
        declaredPurpose = VideoConsentPurpose.PASSENGER_FRONT,
        signerLabel = "Conductor",
    )

    @Test
    fun `parked always shows video`() {
        assertEquals(
            VideoAccess.SHOW_VIDEO,
            VideoAccessPolicy.evaluate(IduCarDrivingState.Parked, null, null, null),
        )
        assertEquals(
            VideoAccess.SHOW_VIDEO,
            VideoAccessPolicy.evaluate(
                IduCarDrivingState.Parked,
                carForbidsVideo = true,
                activeConsent = null,
                currentTripId = null,
            ),
        )
    }

    @Test
    fun `moving without consent is audio only`() {
        assertEquals(
            VideoAccess.AUDIO_ONLY,
            VideoAccessPolicy.evaluate(
                IduCarDrivingState.Moving(40),
                carForbidsVideo = false,
                activeConsent = null,
                currentTripId = "trip-1",
            ),
        )
    }

    @Test
    fun `moving with a consent for the current trip shows video`() {
        assertEquals(
            VideoAccess.SHOW_VIDEO,
            VideoAccessPolicy.evaluate(
                IduCarDrivingState.Moving(40),
                carForbidsVideo = true,
                activeConsent = consent("trip-1"),
                currentTripId = "trip-1",
            ),
        )
    }

    @Test
    fun `consent from another trip does not count`() {
        assertEquals(
            VideoAccess.AUDIO_ONLY,
            VideoAccessPolicy.evaluate(
                IduCarDrivingState.Moving(null),
                carForbidsVideo = null,
                activeConsent = consent("trip-1"),
                currentTripId = "trip-2",
            ),
        )
    }

    @Test
    fun `unknown with no car restriction shows video`() {
        assertEquals(
            VideoAccess.SHOW_VIDEO,
            VideoAccessPolicy.evaluate(
                IduCarDrivingState.Unknown,
                carForbidsVideo = null,
                activeConsent = null,
                currentTripId = null,
            ),
        )
        assertEquals(
            VideoAccess.SHOW_VIDEO,
            VideoAccessPolicy.evaluate(
                IduCarDrivingState.Unknown,
                carForbidsVideo = false,
                activeConsent = null,
                currentTripId = null,
            ),
        )
    }

    @Test
    fun `unknown with car forbidding video behaves like moving`() {
        assertEquals(
            VideoAccess.AUDIO_ONLY,
            VideoAccessPolicy.evaluate(
                IduCarDrivingState.Unknown,
                carForbidsVideo = true,
                activeConsent = null,
                currentTripId = "trip-1",
            ),
        )
        assertEquals(
            VideoAccess.SHOW_VIDEO,
            VideoAccessPolicy.evaluate(
                IduCarDrivingState.Unknown,
                carForbidsVideo = true,
                activeConsent = consent("trip-1"),
                currentTripId = "trip-1",
            ),
        )
    }
}

class TripLifecyclePolicyTest {

    @Test
    fun `moving with no open trip starts one`() {
        val decision = TripLifecyclePolicy.reduce(
            TripLifecycleState(),
            IduCarDrivingState.Moving(30),
            nowMillis = 1_000L,
            newTripId = "trip-1",
        )
        assertEquals("trip-1", decision.next.tripId)
        assertTrue(decision.startedTrip)
        assertFalse(decision.endedTrip)
    }

    @Test
    fun `moving with an open trip keeps it`() {
        val decision = TripLifecyclePolicy.reduce(
            TripLifecycleState(tripId = "trip-1"),
            IduCarDrivingState.Moving(30),
            nowMillis = 2_000L,
            newTripId = "trip-2",
        )
        assertEquals("trip-1", decision.next.tripId)
        assertFalse(decision.startedTrip)
    }

    @Test
    fun `parked starts the ten minute window`() {
        val decision = TripLifecyclePolicy.reduce(
            TripLifecycleState(tripId = "trip-1"),
            IduCarDrivingState.Parked,
            nowMillis = 5_000L,
            newTripId = "trip-2",
        )
        assertEquals("trip-1", decision.next.tripId)
        assertEquals(5_000L, decision.next.parkedSinceMillis)
        assertFalse(decision.endedTrip)
    }

    @Test
    fun `parked less than ten minutes keeps the trip`() {
        val decision = TripLifecyclePolicy.reduce(
            TripLifecycleState(tripId = "trip-1", parkedSinceMillis = 5_000L),
            IduCarDrivingState.Parked,
            nowMillis = 5_000L + TripLifecyclePolicy.PARKED_END_WINDOW_MILLIS - 1,
            newTripId = "trip-2",
        )
        assertEquals("trip-1", decision.next.tripId)
        assertFalse(decision.endedTrip)
    }

    @Test
    fun `ten continuous parked minutes end the trip`() {
        val decision = TripLifecyclePolicy.reduce(
            TripLifecycleState(tripId = "trip-1", parkedSinceMillis = 5_000L),
            IduCarDrivingState.Parked,
            nowMillis = 5_000L + TripLifecyclePolicy.PARKED_END_WINDOW_MILLIS,
            newTripId = "trip-2",
        )
        assertEquals(null, decision.next.tripId)
        assertTrue(decision.endedTrip)
    }

    @Test
    fun `unknown breaks the parked streak without ending the trip`() {
        val decision = TripLifecyclePolicy.reduce(
            TripLifecycleState(tripId = "trip-1", parkedSinceMillis = 5_000L),
            IduCarDrivingState.Unknown,
            nowMillis = 6_000L,
            newTripId = "trip-2",
        )
        assertEquals("trip-1", decision.next.tripId)
        assertEquals(null, decision.next.parkedSinceMillis)
        assertFalse(decision.endedTrip)
    }

    @Test
    fun `a new moving state after an end starts a fresh trip`() {
        val ended = TripLifecyclePolicy.reduce(
            TripLifecycleState(tripId = "trip-1", parkedSinceMillis = 0L),
            IduCarDrivingState.Parked,
            nowMillis = TripLifecyclePolicy.PARKED_END_WINDOW_MILLIS,
            newTripId = "trip-2",
        )
        val restarted = TripLifecyclePolicy.reduce(
            ended.next,
            IduCarDrivingState.Moving(10),
            nowMillis = TripLifecyclePolicy.PARKED_END_WINDOW_MILLIS + 1,
            newTripId = "trip-2",
        )
        assertEquals("trip-2", restarted.next.tripId)
        assertTrue(restarted.startedTrip)
    }

    @Test
    fun `session end closes the trip`() {
        val decision = TripLifecyclePolicy.endSession(TripLifecycleState(tripId = "trip-1"))
        assertEquals(null, decision.next.tripId)
        assertTrue(decision.endedTrip)
    }
}
