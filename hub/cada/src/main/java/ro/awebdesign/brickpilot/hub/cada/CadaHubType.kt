package ro.awebdesign.brickpilot.hub.cada

import android.content.Context
import android.os.ParcelUuid
import ro.awebdesign.brickpilot.hub.HubType
import ro.awebdesign.brickpilot.hub.MotorHub

/** Hubul CaDA cu două motoare („CaDA PAIR xxxx”); nu își anunță serviciul, se recunoaște după nume. */
object CadaHubType : HubType {
    override val id = "cada"
    override val displayName = "CaDA hub"
    override val notFoundHint = "CaDA hub not found. Turn it on and switch off its remote."

    override fun matches(services: List<ParcelUuid>, deviceName: String) = CadaHubController.isCadaName(deviceName)

    override fun create(context: Context, listener: MotorHub.Listener): MotorHub = CadaHubController(context, listener)
}
