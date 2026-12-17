package io.github.mayberryjp.polarpaper

import org.junit.Assert.*
import org.junit.Test

class HrvReferencesTest {
    @Test fun ageBoundariesSelectPublishedQuartilesAndTheConfiguredGroup() {
        val young = referenceFor(UserProfile(25, ReferenceGender.FEMALE))!!
        assertEquals(ReferenceBand(4.9, 40.3), young.pnn50)
        assertEquals(ReferenceBand(26.1, 54.5), young.rmssd)
        assertEquals(young, referenceFor(UserProfile(34, ReferenceGender.FEMALE)))
        val next = referenceFor(UserProfile(35, ReferenceGender.FEMALE))!!
        assertEquals("35-44", next.ageBand)
        assertEquals(ReferenceBand(22.4, 45.7), next.rmssd)
        val male = referenceFor(UserProfile(74, ReferenceGender.MALE))!!
        assertEquals(ReferenceBand(0.0, 4.8), male.pnn50)
        assertEquals(ReferenceBand(20.1, 35.4), male.sdnn)
        assertEquals(ReferenceBand(2.0, 4.0), male.cvRr)
    }

    @Test fun missingOrUnstudiedProfilesDoNotReceiveAnInventedRange() {
        assertNull(referenceFor(UserProfile(24, ReferenceGender.FEMALE)))
        assertNull(referenceFor(UserProfile(75, ReferenceGender.MALE)))
        assertNull(referenceFor(UserProfile(35)))
        assertNull(referenceFor(UserProfile(gender = ReferenceGender.FEMALE)))
    }
}
