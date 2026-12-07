package ph.tollwise.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import ph.tollwise.core.toll.VehicleClass

private val Context.dataStore by preferencesDataStore(name = "settings")

class SettingsStore(private val context: Context) {
    private val vehicleKey = stringPreferencesKey("vehicle_class")
    private val plazaTipKey = booleanPreferencesKey("plaza_tip_seen")
    private val voiceMutedKey = booleanPreferencesKey("voice_muted")
    private val plateDigitKey = intPreferencesKey("plate_digit")

    val vehicleClass: Flow<VehicleClass> = context.dataStore.data.map { prefs ->
        prefs[vehicleKey]?.let { name -> VehicleClass.entries.firstOrNull { it.name == name } } ?: VehicleClass.CLASS_1
    }

    /** True once the user dismissed the "yellow dots are toll plazas" tip. */
    val plazaTipSeen: Flow<Boolean> = context.dataStore.data.map { it[plazaTipKey] ?: false }

    val voiceMuted: Flow<Boolean> = context.dataStore.data.map { it[voiceMutedKey] ?: false }

    /** Last digit of the plate (0–9), for number coding. Null if the user hasn't set it. */
    val plateDigit: Flow<Int?> = context.dataStore.data.map { prefs -> prefs[plateDigitKey]?.takeIf { it in 0..9 } }

    suspend fun setVehicleClass(value: VehicleClass) {
        context.dataStore.edit { it[vehicleKey] = value.name }
    }

    suspend fun setPlazaTipSeen() {
        context.dataStore.edit { it[plazaTipKey] = true }
    }

    suspend fun setPlateDigit(digit: Int?) {
        context.dataStore.edit { if (digit == null) it.remove(plateDigitKey) else it[plateDigitKey] = digit }
    }

    suspend fun setVoiceMuted(muted: Boolean) {
        context.dataStore.edit { it[voiceMutedKey] = muted }
    }
}
