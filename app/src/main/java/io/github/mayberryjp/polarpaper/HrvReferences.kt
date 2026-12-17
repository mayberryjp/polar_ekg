package io.github.mayberryjp.polarpaper

enum class ReferenceGender(val label: String) { FEMALE("Female"), MALE("Male") }

data class UserProfile(val age: Int? = null, val gender: ReferenceGender? = null) {
    init { require(age == null || age in 1..120) { "Age must be between 1 and 120" } }
}

data class ReferenceBand(val lower: Double, val upper: Double)
data class HrvReference(
    val ageBand: String, val gender: ReferenceGender,
    val rmssd: ReferenceBand, val sdnn: ReferenceBand, val pnn50: ReferenceBand, val cvRr: ReferenceBand,
)

// Voss et al. 2015, S1 Complementary Statistics, Tables C/E: 25th-75th percentiles.
// pNN50 is already in percent in S1; cvNN is a ratio, converted here to percent.
private val femaleBands = listOf(
    listOf(26.1, 54.5, 35.4, 58.1, 4.9, 40.3, 4.0, 6.0),
    listOf(22.4, 45.7, 32.9, 53.7, 2.1, 28.4, 4.0, 6.0),
    listOf(16.9, 31.3, 26.5, 44.5, 0.5, 9.5, 3.0, 5.0),
    listOf(13.2, 27.3, 22.8, 35.2, 0.0, 6.0, 3.0, 4.0),
    listOf(11.1, 23.9, 18.7, 32.5, 0.0, 4.6, 2.0, 4.0),
)
private val maleBands = listOf(
    listOf(26.2, 48.5, 36.4, 58.9, 5.3, 30.3, 4.0, 6.0),
    listOf(20.9, 39.0, 32.3, 53.1, 1.9, 18.8, 4.0, 6.0),
    listOf(15.7, 29.6, 26.1, 44.3, 0.3, 8.4, 3.0, 5.0),
    listOf(12.5, 24.8, 22.0, 39.3, 0.0, 3.7, 3.0, 4.0),
    listOf(11.8, 23.4, 20.1, 35.4, 0.0, 4.8, 2.0, 4.0),
)

fun referenceFor(profile: UserProfile): HrvReference? {
    val age = profile.age ?: return null
    val gender = profile.gender ?: return null
    if (age !in 25..74) return null
    val index = (age - 25) / 10
    val values = (if (gender == ReferenceGender.FEMALE) femaleBands else maleBands)[index]
    val lowerAge = 25 + index * 10
    return HrvReference("$lowerAge-${lowerAge + 9}", gender,
        ReferenceBand(values[0], values[1]), ReferenceBand(values[2], values[3]),
        ReferenceBand(values[4], values[5]), ReferenceBand(values[6], values[7]))
}
