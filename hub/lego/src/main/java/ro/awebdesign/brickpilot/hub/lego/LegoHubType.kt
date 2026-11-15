package ro.awebdesign.brickpilot.hub.lego

import android.content.Context
import android.os.ParcelUuid
import ro.awebdesign.brickpilot.hub.HubType
import ro.awebdesign.brickpilot.hub.MotorHub

/** LEGO Technic Hub 88012 (LEGO Wireless Protocol), recunoscut după serviciul LWP anunțat. */
object LegoHubType : HubType {
    private val SERVICE = ParcelUuid(LegoHubController.SERVICE_UUID)

    override val id = "lego"
    override val displayName = "LEGO Technic Hub"
    override val notFoundHint = "Hub not found. Hold the green button until it blinks white."

    override fun matches(services: List<ParcelUuid>, deviceName: String) = SERVICE in services

    override fun create(context: Context, listener: MotorHub.Listener): MotorHub = LegoHubController(context, listener)
}
