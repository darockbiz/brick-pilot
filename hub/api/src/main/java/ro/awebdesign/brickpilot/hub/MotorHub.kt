package ro.awebdesign.brickpilot.hub

import android.bluetooth.BluetoothDevice

/**
 * Contractul comun al tuturor controllerelor de motoare (LEGO, CaDA, ...).
 * Aplicația vorbește doar cu această interfață; fiecare librărie hub-* o implementează
 * și își descrie hubul printr-un HubType.
 *
 * Portul A e motorul stâng, portul B e motorul drept (tipul 1, diferențial).
 */
interface MotorHub {

    enum class State { IDLE, SCANNING, CONNECTING, READY, DISCONNECTED, FAILED }

    /** Culorile cerute de aplicație; un hub fără LED colorat le interpretează cum poate. */
    enum class Led { OFF, BLUE, GREEN, RED }

    /** Evenimentele hubului, livrate pe thread-ul principal. */
    interface Listener {
        fun onStateChanged(state: State, message: String)

        /** Un motor a fost conectat sau scos dintr-un port (doar hub-urile care raportează asta). */
        fun onPortAttached(port: Int, typeId: Int, attached: Boolean) {}

        /** Poziția encoderului unui motor, în grade (doar hub-urile cu encoder). */
        fun onEncoder(port: Int, degrees: Int) {}
    }

    val type: HubType
    val state: State
    val isReady: Boolean
    val isBluetoothEnabled: Boolean

    /** Se conectează la un hub găsit deja de HubFinder. */
    fun connectTo(device: BluetoothDevice)

    /** Pornește modul în care se acceptă comenzi de viteză. */
    fun arm()

    /** Viteze -100..100 pentru motorul stâng (A) și cel drept (B). */
    fun setMotors(speedA: Int, speedB: Int)

    /** Frână imediată; dezarmează până la următorul arm(). */
    fun emergencyBrake()

    fun setLed(color: Led)

    /** Frânează, apoi închide conexiunea. */
    fun disconnect()

    /** Eliberează resursele; obiectul nu mai poate fi folosit după aceea. */
    fun close()

    companion object {
        const val PORT_A = 0x00
        const val PORT_B = 0x01
    }
}
