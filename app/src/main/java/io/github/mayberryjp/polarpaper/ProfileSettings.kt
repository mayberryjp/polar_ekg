package io.github.mayberryjp.polarpaper

import android.content.Context
import android.util.Log
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class ProfileSettings(context: Context, name: String = "profile") {
    private val preferences = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    suspend fun load(): UserProfile = withContext(Dispatchers.IO) {
        val age = if (preferences.contains("age")) preferences.getInt("age", 0) else null
        val gender = preferences.getString("gender", null)?.let { stored ->
            ReferenceGender.entries.firstOrNull { it.name == stored } ?: error("Unknown saved reference gender")
        }
        UserProfile(age, gender)
    }

    suspend fun save(profile: UserProfile) = withContext(Dispatchers.IO) {
        val edit = preferences.edit()
        profile.age?.let { edit.putInt("age", it) } ?: edit.remove("age")
        profile.gender?.let { edit.putString("gender", it.name) } ?: edit.remove("gender")
        check(edit.commit()) { "Unable to save profile settings" }
    }
}

@Composable
fun ProfileSettingsDialog(
    profile: UserProfile, saving: Boolean, onSave: (UserProfile) -> Unit, onDismiss: () -> Unit,
    error: String? = null,
) {
    var age by rememberSaveable { mutableStateOf(profile.age?.toString().orEmpty()) }
    var gender by rememberSaveable { mutableStateOf(profile.gender) }
    var linkError by remember { mutableStateOf(false) }
    val uri = LocalUriHandler.current
    val parsed = age.toIntOrNull()
    val valid = age.isBlank() || parsed != null && parsed in 1..120
    AlertDialog(onDismissRequest = { if (!saving) onDismiss() }, title = { Text("Settings") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(onClick = {
                    try {
                        uri.openUri("https://github.com/mayberryjp/polar_ekg/issues")
                        linkError = false
                    } catch (e: IllegalArgumentException) {
                        Log.e("PolarEKG", "Unable to open requests and issues", e)
                        linkError = true
                    }
                }) { Text("Requests and issues") }
                if (linkError) Text("Unable to open the link on this device.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                OutlinedTextField(age, onValueChange = { age = it }, label = { Text("Age") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true,
                    isError = !valid, supportingText = if (!valid) ({ Text("Enter an age from 1 to 120") }) else null)
                Text("Gender reference group", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ReferenceGender.entries.forEach { option ->
                        FilterChip(selected = gender == option, onClick = { gender = option }, label = { Text(option.label) })
                    }
                }
                TextButton(onClick = { age = ""; gender = null }) { Text("Clear profile") }
                Text("Saved only on this phone. Study ranges cover ages 25-74.", style = MaterialTheme.typography.bodySmall)
                if (error != null) Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(UserProfile(parsed, gender)) }, enabled = valid && !saving) {
                Text(if (saving) "Saving..." else "Save")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !saving) { Text("Cancel") } })
}

@Composable
fun MethodHelpDialog(onDismiss: () -> Unit) {
    val uri = LocalUriHandler.current
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Metrics & rhythm") },
        text = {
            Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("References are the middle 50% (25th-75th percentiles) of a healthy study group, not medical normal limits.")
                Text("Voss et al. 2015: 1,906 adults, five minutes resting supine, with artifact/ectopic correction. " +
                    "Our 60-second or entire-session RR estimates are not equivalent.", style = MaterialTheme.typography.bodySmall)
                Text("RMSSD: successive RR variation. SDNN: sample RR standard deviation. " +
                    "pNN50 and pNN200: differences >50 or >200 ms / accepted RR count. CV (RR): 100 x SDNN / mean RR. " +
                    "The HRV log score is 15 x ln(RMSSD), without the other app's noise filters.",
                    style = MaterialTheme.typography.bodySmall)
                Text("Arrhythmia flags are not clinically validated. Ectopic counts are possible short/long RR patterns, " +
                    "not confirmed PACs or PVCs. Flags / peaks is not an ectopic burden. Other episodes include long RR, " +
                    "irregular, fast, and slow patterns.",
                    style = MaterialTheme.typography.bodySmall)
                Text("Ectopic review needs 11 consecutive detected QRS peaks. Sustained patterns need at least 30 seconds " +
                    "and 20 valid RR intervals. One clean minute is enough; poor contact, noise, and missed detections can still prevent review.",
                    style = MaterialTheme.typography.bodySmall)
                Text("Paper reads left to right, then top to bottom. New beats enter at the lower-right LIVE edge. " +
                    "25 mm/s and 10 mm/mV use a schematic, not screen-calibrated grid.",
                    style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { uri.openUri("https://doi.org/10.1371/journal.pone.0118308.s001") }) {
                    Text("Reference source - Tables C / E")
                }
            }
        }, confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } })
}
