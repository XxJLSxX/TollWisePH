package ph.tollwise.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import ph.tollwise.core.toll.VehicleClass

private val Context.dataStore by preferencesDataStore(name = "settings")

class SettingsStore(private val context: Context) {
    private val vehicleKey = stringPreferencesKey("vehicle_class")

    val vehicleClass: Flow<VehicleClass> = context.dataStore.data.map { prefs ->
        prefs[vehicleKey]?.let { name -> VehicleClass.entries.firstOrNull { it.name == name } } ?: VehicleClass.CLASS_1
    }

    suspend fun setVehicleClass(value: VehicleClass) {
        context.dataStore.edit { it[vehicleKey] = value.name }
    }
}
