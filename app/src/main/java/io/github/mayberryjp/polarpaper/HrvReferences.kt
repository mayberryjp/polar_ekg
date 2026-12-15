package io.github.mayberryjp.polarpaper

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp

private data class StudyReference(val rmssdMean: Double, val rmssdSd: Double, val sdnnMean: Double, val sdnnSd: Double)

// Voss et al. (2015), Tables 5 and 7: published mean and SD, not clinical reference limits.
private val femaleReferences = listOf(
    StudyReference(42.9, 22.8, 48.7, 19.0), StudyReference(35.4, 18.5, 45.4, 20.5),
    StudyReference(26.3, 13.6, 36.9, 13.8), StudyReference(21.4, 11.9, 30.6, 12.4),
    StudyReference(19.1, 11.8, 27.8, 11.8),
)
private val maleReferences = listOf(
    StudyReference(39.7, 19.9, 50.0, 20.9), StudyReference(32.0, 16.5, 44.6, 16.8),
    StudyReference(23.0, 10.9, 36.8, 14.6), StudyReference(19.9, 11.1, 32.8, 14.7),
    StudyReference(19.1, 10.7, 29.6, 13.2),
)

@Composable
fun HrvReferenceButton() {
    var open by rememberSaveable { mutableStateOf(false) }
    var age by rememberSaveable { mutableIntStateOf(-1) }
    var female by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var choosingAge by remember { mutableStateOf(false) }
    val bands = listOf("25-34", "35-44", "45-54", "55-64", "65-74")
    val uri = LocalUriHandler.current
    TextButton(onClick = { open = true }) { Text("Age reference data") }
    if (open) AlertDialog(onDismissRequest = { open = false }, title = { Text("Population references") },
        text = {
            Column(Modifier.heightIn(max = 470.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Published study means and standard deviations, not medical normal/abnormal cutoffs.")
                Box {
                    OutlinedButton(onClick = { choosingAge = true }) { Text(if (age >= 0) "Age ${bands[age]}" else "Choose age band") }
                    DropdownMenu(expanded = choosingAge, onDismissRequest = { choosingAge = false }) {
                        bands.forEachIndexed { index, band ->
                            DropdownMenuItem(text = { Text(band) }, onClick = { age = index; choosingAge = false })
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = female == true, onClick = { female = true }, label = { Text("Female study") })
                    FilterChip(selected = female == false, onClick = { female = false }, label = { Text("Male study") })
                }
                val group = female
                if (age >= 0 && group != null) {
                    val reference = (if (group) femaleReferences else maleReferences)[age]
                    Text("Mean +/- 1 SD (ms)", style = MaterialTheme.typography.labelLarge)
                    Text("RMSSD  ${reference.rmssdMean.display()} +/- ${reference.rmssdSd.display()} ms")
                    Text("SDNN     ${reference.sdnnMean.display()} +/- ${reference.sdnnSd.display()} ms")
                }
                Text("Source: 1,906 healthy adults, 5-minute supine ECG after 5-10 minutes of rest, " +
                    "with visual review and ectopic/artifact correction. Only ages 25-74 were studied. " +
                    "Age/study-group choices remain on this screen and are not added to recordings.",
                    style = MaterialTheme.typography.bodySmall)
                Text("Our live 60-second and whole-session, bounds-screened RR values are not equivalent to that protocol. " +
                    "These are context, not a score for your current recording. pNN50 references are omitted because the study's normalization differs.",
                    style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { uri.openUri("https://doi.org/10.1371/journal.pone.0118308") }) {
                    Text("Voss et al. 2015 - source tables")
                }
            }
        }, confirmButton = { TextButton(onClick = { open = false }) { Text("Done") } })
}
