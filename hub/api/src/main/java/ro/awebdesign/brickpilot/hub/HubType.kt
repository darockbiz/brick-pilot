package ro.awebdesign.brickpilot.hub

import android.content.Context
import android.os.ParcelUuid

/**
 * Descrierea unui tip de controller: cum îl recunoaște HubFinder la scanare și cum se creează
 * legătura cu el. Fiecare librărie hub-* exportă un singur obiect HubType
 * (de ex. LegoHubType, CadaHubType); un controller nou înseamnă doar o librărie nouă.
 */
interface HubType {
    /** Identificator stabil, potrivit pentru preferințe și loguri ("lego", "cada"). */
    val id: String

    /** Numele afișat utilizatorului. */
    val displayName: String

    /** Ce i se spune utilizatorului când hubul nu e găsit la scanare. */
    val notFoundHint: String

    /** true dacă reclama BLE (serviciile anunțate și numele) e a acestui hub. */
    fun matches(services: List<ParcelUuid>, deviceName: String): Boolean

    fun create(context: Context, listener: MotorHub.Listener): MotorHub
}
